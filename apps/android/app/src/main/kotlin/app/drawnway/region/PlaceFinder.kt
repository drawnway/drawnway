package app.drawnway.region

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.util.Log
import app.drawnway.core.FoundPlace
import app.drawnway.core.Point
import app.drawnway.metersApart
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.text.Normalizer
import java.util.Locale

private const val TAG = "PlaceFinder"

/** Places are kept as whole numbers of this part of a degree, about a meter. */
private const val SCALE = 100_000.0
private const val SHOWN = 12
private const val FEWEST_LETTERS = 2
private const val MOST_WORDS = 8

private val MARKS = Regex("""\p{Mn}+""")
private val SIGNS = Regex("""([\u3040-\u30ff\u3400-\u9fff])""")
private val WORDS = Regex("""[\p{L}\p{N}_]+""")

/** What a search asks: the words of a name and, when one was typed, a house number. */
internal class PlaceQuery(
    val words: List<String>,
    val number: String?,
) {
    /** Every word begins one of the name. With [anywhere], or one of the area it is in. */
    fun match(anywhere: Boolean): String = words.joinToString(" ") { if (anywhere) "$it*" else "name:$it*" }
}

/** Small letters with no accents, and each Chinese or Japanese sign a word: as the file was written. */
internal fun wordsOf(text: String): List<String> {
    val plain = Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "").lowercase(Locale.ROOT)
    return WORDS.findAll(plain.replace(SIGNS, " $1 ")).map { it.value }.toList()
}

/** The ways to read what was typed, the likeliest first. "Rua Augusta 100" has a house number, "Rua 7" does not. */
internal fun queriesOf(text: String): List<PlaceQuery> {
    val words = wordsOf(text).take(MOST_WORDS)
    if (words.sumOf(String::length) < FEWEST_LETTERS) return emptyList()
    val whole = PlaceQuery(words, null)
    val at = words.indexOfLast { it.first().isDigit() }
    if (at < 1) return listOf(whole)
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
    ): List<FoundPlace> =
        withContext(io) {
            val queries = queriesOf(text)
            val files = regions.places(near)
            // First by name alone: with the area too, a common word brings every street of a quarter.
            listOf(false, true).firstNotNullOfOrNull { anywhere ->
                queries.firstNotNullOfOrNull { query -> files.flatMap { ask(it, query, anywhere, near) }.ifEmpty { null } }
            }
        }.orEmpty().take(SHOWN).map { found -> found.copy(awayM = here?.let { metersApart(it, found.point) }) }

    private fun ask(
        places: SQLiteDatabase,
        query: PlaceQuery,
        anywhere: Boolean,
        near: Point?,
    ): List<FoundPlace> =
        try {
            val at = near ?: Point(0.0, 0.0)
            val position = arrayOf((at.lat * SCALE).toLong().toString(), (at.lng * SCALE).toLong().toString())
            places
                .rawQuery(
                    if (near == null) FIND else FIND_NEAR,
                    arrayOf(query.number.orEmpty(), query.match(anywhere)) + if (near == null) emptyArray() else position,
                ).use { row ->
                    buildList {
                        while (row.moveToNext()) {
                            val name = if (row.isNull(NUMBER)) row.getString(NAME) else "${row.getString(NAME)}, ${query.number}"
                            add(FoundPlace(name, row.getString(AREA), Point(row.getLong(LAT) / SCALE, row.getLong(LON) / SCALE), null))
                        }
                    }
                }
        } catch (e: SQLiteException) {
            Log.w(TAG, "The places could not be searched", e)
            emptyList()
        } catch (e: IllegalStateException) {
            // The region was deleted or replaced while this was asked.
            Log.w(TAG, "The places were closed", e)
            emptyList()
        }
}

private const val NAME = 0
private const val AREA = 1
private const val LAT = 2
private const val LON = 3
private const val NUMBER = 4

/** A short name that matches is nearer to what was typed than a long one. */
private const val PLACES =
    "SELECT p.name, a.name, ifnull(h.lat, p.lat), ifnull(h.lon, p.lon), h.number FROM words w " +
        "JOIN place p ON p.id = w.docid JOIN area a ON a.id = p.area " +
        "LEFT JOIN house h ON h.street = p.id AND h.number = ? WHERE words MATCH ? " +
        "ORDER BY h.number IS NULL, p.rank + length(p.name) * 0.05"
private const val FIND = "$PLACES LIMIT $SHOWN"

/** 50 km away counts as much as being five ranks less important. */
private const val FIND_NEAR =
    "$PLACES + 10.0 * (abs(p.lat - ?3) + abs(p.lon - ?4)) / (abs(p.lat - ?3) + abs(p.lon - ?4) + 50000) LIMIT $SHOWN"
