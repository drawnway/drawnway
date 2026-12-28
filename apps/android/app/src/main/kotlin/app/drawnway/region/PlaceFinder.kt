package app.drawnway.region

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.util.Log
import app.drawnway.core.FoundPlace
import app.drawnway.core.KnownWord
import app.drawnway.core.Point
import app.drawnway.core.meantWord
import app.drawnway.metersApart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

private const val TAG = "PlaceFinder"

/** Places are kept as whole numbers of this part of a degree, about a meter. */
internal const val SCALE = 100_000.0
private const val SHOWN = 12

/** With a number typed, more streets are looked at: the register, read after, may know the house of a later one. */
private const val LOOKED_AT = 60
private const val FEWEST_LETTERS = 2

/** A slip is looked for only in words this long, in both of their ends: one slip leaves one of the ends whole. */
private const val LONG_WORD = 5
private const val END = 2
private const val MOST_WORDS = 8

/** A house further from a point of its street is on another one of that name. */
private const val SAME_STREET_M = 5_000.0

/** The very house typed goes before a neighbour of it on another street, unless that street is over 5 km nearer. */
private const val EXACT = 1.0

/** Names written two ways: Luis and Luiz, Perez and Peres. A plural only loses a letter that its beginning does without. */
private val TWO_WAYS = Regex("""(?<=\p{L}{2})([ieo][sz])$""")

private val MARKS = Regex("""\p{Mn}+""")
private val SIGNS = Regex("""([\u3040-\u30ff\u3400-\u9fff])""")
private val WORDS = Regex("""[\p{L}\p{N}_]+""")

/** What a search asks: the words of a name and, when one was typed, a house number. */
internal class PlaceQuery(
    val words: List<String>,
    val number: String?,
) {
    /** Every word begins one of the name. With [anywhere], or one of the area it is in. */
    fun match(anywhere: Boolean): String =
        words.joinToString(" ") { word ->
            val start = if (TWO_WAYS.containsMatchIn(word)) word.dropLast(1) else word
            if (anywhere) "$start*" else "name:$start*"
        }
}

/**
 * A place found, with the number typed when it [isStreet], which can have it: a shop has none. [house] is the number of the house its
 * point is of, the nearest one the map has: with another number, or none, the place is only about there.
 */
internal fun PlaceQuery.answeredBy(
    place: FoundPlace,
    house: String?,
    isStreet: Boolean,
    score: Double,
): Ranked {
    val asked = number ?: return Ranked(place, hasHouse = false, score)
    if (!isStreet) return Ranked(place, hasHouse = false, score)
    val numbered = place.copy(name = "${place.name}, $asked", approximate = !asked.equals(house, ignoreCase = true))
    return Ranked(numbered, hasHouse = house != null && isNeighbor(house, asked), score)
}

private fun isNeighbor(
    house: String,
    asked: String,
): Boolean = abs(house.leadingNumber() - asked.leadingNumber()) <= NEIGHBOR

internal fun String.leadingNumber(): Int = takeWhile { it in '0'..'9' }.toIntOrNull() ?: 0

/** Small letters with no accents, and each Chinese or Japanese sign a word: as the file was written. */
internal fun wordsOf(text: String): List<String> {
    val plain = Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "").lowercase(Locale.ROOT)
    return WORDS.findAll(plain.replace(SIGNS, " $1 ")).map { it.value }.toList()
}

/**
 * The ways to read what was typed, the likeliest first. In "25 de Março" and in "10 Downing Street"
 * the number is tried as part of the name, then as a house.
 */
internal fun queriesOf(text: String): List<PlaceQuery> {
    val words = wordsOf(text).take(MOST_WORDS)
    if (words.sumOf(String::length) < FEWEST_LETTERS) return emptyList()
    val whole = PlaceQuery(words, null)
    val at = words.indexOfLast { it.first().isDigit() }
    if (at < 0 || words.size < 2) return listOf(whole)
    return listOf(whole, PlaceQuery(words.filterIndexed { index, _ -> index != at }, words[at]))
}

/** Finds streets and places by name in the regions kept on the device, with no network. */
internal class PlaceFinder(
    private val regions: ReadyRegions,
    private val io: CoroutineDispatcher,
) {
    /**
     * The best first: what the name says, how important the place is and how near to [near].
     * How far each is comes from [here], where the driver is.
     */
    suspend fun find(
        text: String,
        near: Point?,
        here: Point?,
    ): List<FoundPlace> = search(text, near, here, SHOWN)

    private suspend fun search(
        text: String,
        near: Point?,
        here: Point?,
        most: Int,
    ): List<FoundPlace> =
        withContext(io) {
            stoppable { stop ->
                val files = regions.places(near)
                // First by name alone: with the area too, a common word brings every street of a quarter.
                val named = { asked: String ->
                    listOf(false, true).firstNotNullOfOrNull { anywhere ->
                        queriesOf(asked).firstNotNullOfOrNull { query ->
                            bestOf(files.flatMap { ask(it, query, anywhere, near, stop) }, most).ifEmpty { null }
                        }
                    }
                }
                named(text) ?: meant(text, files, stop)?.let(named)
            }
        }.orEmpty().map { found -> found.copy(awayM = here?.let { metersApart(it, found.point) }) }

    /** Where the house [number] of [street] is. Null when the regions kept do not have that very one. */
    suspend fun house(
        street: FoundPlace,
        number: String,
    ): Point? {
        val asked = "${street.name} $number"
        // All that were looked at: names that only begin alike could leave the one meant out of a short list.
        val streets = search(street.name, near = street.point, here = street.point, most = LOOKED_AT)
        return houseOn(street, streets, number, search(asked, near = street.point, here = street.point, most = LOOKED_AT))
    }

    /** The text with each slip put right by the names of the regions kept, or null when they know no better. */
    suspend fun corrected(text: String): String? = withContext(io) { stoppable { stop -> meant(text, regions.places(null), stop) } }

    private fun meant(
        text: String,
        files: List<SQLiteDatabase>,
        stop: CancellationSignal,
    ): String? {
        val typed = wordsOf(text).take(MOST_WORDS)
        val meant =
            typed.map { word ->
                if (word.length < LONG_WORD) return@map word
                val alike = files.flatMap { wordsLike(it, word, stop) }
                meantWord(word, alike.filter { it.word == word }.sumOf(KnownWord::uses), alike) ?: word
            }
        return meant.takeIf { it != typed }?.joinToString(" ")
    }

    private fun wordsLike(
        places: SQLiteDatabase,
        word: String,
        stop: CancellationSignal,
    ): List<KnownWord> =
        reading(emptyList()) {
            // Of this connection alone, and gone with it: the file is not written to.
            places.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS temp.vocab USING fts4aux(main, words)")
            val lengths = arrayOf((word.length - 1).toString(), (word.length + 1).toString())
            places.rawQuery(WORDS_LIKE, lengths + word.take(END) + word.takeLast(END), stop).use { row ->
                buildList { while (row.moveToNext()) add(KnownWord(row.getString(0), row.getInt(1).toUInt())) }
            }
        }

    private fun <T> reading(
        nothing: T,
        read: () -> T,
    ): T =
        try {
            read()
        } catch (e: SQLiteException) {
            Log.w(TAG, "The places could not be searched", e)
            nothing
        } catch (e: IllegalStateException) {
            // The region was deleted or replaced while this was asked.
            Log.w(TAG, "The places were closed", e)
            nothing
        }

    private fun ask(
        places: SQLiteDatabase,
        query: PlaceQuery,
        anywhere: Boolean,
        near: Point?,
        stop: CancellationSignal,
    ): List<Ranked> =
        reading(emptyList()) {
            val at = near ?: Point(0.0, 0.0)
            val registered = registerOf(places, query.number)
            val position = arrayOf((at.lat * SCALE).toLong().toString(), (at.lng * SCALE).toLong().toString())
            places
                .rawQuery(
                    if (near == null) FIND else FIND_NEAR,
                    arrayOf(query.number.orEmpty(), query.match(anywhere)) + if (near == null) emptyArray() else position,
                    stop,
                ).use { row ->
                    buildList {
                        while (row.moveToNext()) {
                            val mapped = MappedHouse(row.getString(NUMBER), Point(row.getLong(LAT) / SCALE, row.getLong(LON) / SCALE))
                            val inRegister = registered(row.getLong(ID))
                            val house = nearerHouse(query.number, mapped, inRegister)
                            val place = FoundPlace(row.getString(NAME), row.getString(AREA), house.point, null)
                            val isStreet = row.getInt(IS_STREET) != 0 || inRegister != null
                            add(query.answeredBy(place, house.number, isStreet, row.getDouble(SCORE)))
                        }
                    }
                }
        }
}

/** A place as one file ranks it, to be set among those of the others. */
internal class Ranked(
    val place: FoundPlace,
    val hasHouse: Boolean,
    val score: Double,
)

/** Whether an [area] of the regions kept, as "Quarter, Town", is of the town that a [detail] from any search tells of. */
private fun isInTown(
    area: String,
    detail: String,
): Boolean {
    val town = wordsOf(area.substringAfterLast(','))
    return town.isEmpty() || detail.isBlank() || detail.split(',').any { wordsOf(it) == town }
}

/**
 * The house [number] among [houses] that is of the [street] picked. Another one of the same name can be near, so the one
 * meant is the nearest of the [streets] in its town, and the house has to be in the same area as that one.
 */
internal fun houseOn(
    street: FoundPlace,
    streets: List<FoundPlace>,
    number: String,
    houses: List<FoundPlace>,
): Point? {
    val nearest = { found: List<FoundPlace>, asked: String ->
        val words = wordsOf(asked)
        found
            .filter { !it.approximate && wordsOf(it.name) == words && (it.awayM ?: 0.0) <= SAME_STREET_M }
            .minByOrNull { it.awayM ?: 0.0 }
    }
    val meant = nearest(streets.filter { isInTown(it.detail, street.detail) }, street.name) ?: return null
    return nearest(houses.filter { it.detail == meant.detail }, "${street.name} $number")?.point
}

/** The first of all the files together, in the order each of them has. */
internal fun bestOf(
    found: List<Ranked>,
    most: Int = SHOWN,
): List<FoundPlace> =
    found
        .sortedWith(compareByDescending(Ranked::hasHouse).thenBy { it.score - if (it.hasHouse && !it.place.approximate) EXACT else 0.0 })
        .take(most)
        .map(Ranked::place)

/** Runs [search] with a signal that stops it in the middle when nobody waits for it any more, as with each letter typed. */
private suspend fun <T> stoppable(search: (CancellationSignal) -> T): T =
    coroutineScope {
        val stop = CancellationSignal()
        val watch =
            launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    stop.cancel()
                }
            }
        try {
            search(stop)
        } catch (e: OperationCanceledException) {
            throw CancellationException("the search was given up", e)
        } finally {
            watch.cancel()
        }
    }

/** Words of the length of one, give or take a letter, that begin or end as it does, and how many places have each. */
private const val WORDS_LIKE =
    "SELECT term, documents FROM temp.vocab WHERE col = '*' AND length(term) BETWEEN CAST(?1 AS INTEGER) AND CAST(?2 AS INTEGER) " +
        "AND (substr(term, 1, 2) = ?3 OR substr(term, -2) = ?4)"
private const val NAME = 0
private const val AREA = 1
private const val LAT = 2
private const val LON = 3
private const val NUMBER = 4
private const val IS_STREET = 5
private const val ID = 6
private const val SCORE = 7

/** A house this near in number to the one typed puts its street before the others. */
private const val NEIGHBOR = 100

/** A short name that matches is nearer to what was typed than a long one. */
private const val RANK = "p.rank + length(p.name) * 0.05"

/** 50 km away counts as much as being five ranks less important. */
private const val RANK_NEAR =
    "$RANK + 10.0 * (abs(p.lat - ?3) + abs(p.lon - ?4)) / (abs(p.lat - ?3) + abs(p.lon - ?4) + 50000)"

/** The file has all of its streets before the other places, and only streets have houses. */
private const val STREET = "p.id <= (SELECT ifnull(max(street), 0) FROM house)"
private const val COLUMNS = "SELECT p.name, a.name, ifnull(h.lat, p.lat), ifnull(h.lon, p.lon), h.number, $STREET, p.id"
private const val PLACES =
    "FROM words w " +
        "JOIN place p ON p.id = w.docid JOIN area a ON a.id = p.area " +
        "LEFT JOIN house h ON h.street = p.id AND h.number = (" +
        "SELECT n.number FROM house n WHERE n.street = p.id AND ?1 <> '' " +
        "ORDER BY n.number <> ?1, abs(CAST(n.number AS INTEGER) - CAST(?1 AS INTEGER)), n.number LIMIT 1) " +
        "WHERE words MATCH ?2 " +
        "ORDER BY h.number IS NULL OR abs(CAST(h.number AS INTEGER) - CAST(?1 AS INTEGER)) > $NEIGHBOR, score LIMIT $LOOKED_AT"
private const val FIND = "$COLUMNS, $RANK AS score $PLACES"
private const val FIND_NEAR = "$COLUMNS, $RANK_NEAR AS score $PLACES"
