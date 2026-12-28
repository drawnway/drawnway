package app.drawnway.region

import android.database.sqlite.SQLiteDatabase
import app.drawnway.core.Point
import kotlin.math.abs

private const val HAS_REGISTER = "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'register'"
private const val HOUSES = "SELECT houses FROM register WHERE street = ?1"

/** What each byte of a value holds, and the bit that says that more follow. */
private const val BITS = 7
private const val LOW = 0x7F
private const val MORE = 0x80
private const val LONGEST = 63

/** A house of a street and where it is. With no [number], [point] is the street itself. */
internal data class MappedHouse(
    val number: String?,
    val point: Point,
)

/** Looks up the house nearest to [number] in the address register of [places], by street. A region made before there was one has none. */
internal fun registerOf(
    places: SQLiteDatabase,
    number: String?,
): (street: Long) -> MappedHouse? {
    val asked = number?.leadingNumber()
    if (asked == null || !places.rawQuery(HAS_REGISTER, null).use { it.moveToFirst() }) return { null }
    return { street ->
        places.rawQuery(HOUSES, arrayOf(street.toString())).use { row ->
            if (row.moveToFirst()) row.getBlob(0)?.let { houseIn(it, asked) } else null
        }
    }
}

/** The one of the two nearer in number to the one [asked]. What the map says goes first. */
internal fun nearerHouse(
    asked: String?,
    mapped: MappedHouse,
    registered: MappedHouse?,
): MappedHouse {
    if (asked == null || registered?.number == null || mapped.number.equals(asked, ignoreCase = true)) return mapped
    val number = mapped.number ?: return registered
    val away = { house: String -> abs(house.leadingNumber() - asked.leadingNumber()) }
    return if (registered.number == asked || away(registered.number) < away(number)) registered else mapped
}

/**
 * The house nearest in number to [asked] among those of a street, or null when what is written makes no sense. They come in the order
 * of their numbers, each as how much further it is than the one before.
 */
internal fun houseIn(
    houses: ByteArray,
    asked: Int,
): MappedHouse? {
    val from = Steps(houses)
    var number = 0L
    var lat = 0L
    var lon = 0L
    var best: MappedHouse? = null
    var away = Long.MAX_VALUE
    while (from.hasMore) {
        number += from.next() ?: return best
        lat += from.next()?.signed() ?: return best
        lon += from.next()?.signed() ?: return best
        val apart = abs(number - asked)
        // Past the number asked, each one is further than the last.
        if (apart >= away) break
        away = apart
        best = MappedHouse(number.toString(), Point(lat / SCALE, lon / SCALE))
    }
    return best
}

private class Steps(
    private val bytes: ByteArray,
) {
    private var at = 0

    val hasMore get() = at < bytes.size

    /** The next value, or null when it is cut short or longer than any is written. */
    fun next(): Long? {
        var value = 0L
        var shift = 0
        while (at < bytes.size && shift < LONGEST) {
            val byte = bytes[at++].toInt()
            value = value or ((byte and LOW).toLong() shl shift)
            if (byte and MORE == 0) return value
            shift += BITS
        }
        return null
    }
}

/** The sign is in the lowest bit. */
private fun Long.signed(): Long = (this ushr 1) xor -(this and 1)
