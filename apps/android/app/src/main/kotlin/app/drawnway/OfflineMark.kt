package app.drawnway

import app.drawnway.core.MapArea
import java.security.MessageDigest

private const val MARK_VERSION = "1"
private const val DONE = "done"
private const val PART = "part"
private const val MARK_LINES = 4
private const val LINE = '\n'
private const val EDGES = 4
private const val HASH_BYTES = 8

/**
 * What the app writes on a part of the map it keeps: its name, the box it covers, and whether
 * its download finished. The map library stores it with the part.
 */
internal data class KeptMark(
    val name: String,
    val area: MapArea,
    /** False from the start of a download until its last tile. A part left so is half a map. */
    val done: Boolean,
)

internal fun encodeKept(mark: KeptMark): ByteArray {
    val area = mark.area
    val edges = listOf(area.south, area.west, area.north, area.east).joinToString(",")
    // The name comes last and whole, whatever it holds, but on one line.
    val name = mark.name.replace(LINE, ' ')
    return listOf(MARK_VERSION, if (mark.done) DONE else PART, edges, name).joinToString(LINE.toString()).encodeToByteArray()
}

/** The mark on a kept part, or null when the app did not write it or cannot read it. */
internal fun decodeKept(bytes: ByteArray): KeptMark? {
    val lines = bytes.decodeToString().split(LINE, limit = MARK_LINES)
    if (lines.size != MARK_LINES) return null
    val (version, state, box, name) = lines
    val edges = box.split(',').mapNotNull(String::toDoubleOrNull)
    if (version != MARK_VERSION || edges.size != EDGES) return null
    val (south, west, north, east) = edges
    return KeptMark(name, MapArea(south, west, north, east), state == DONE)
}

/**
 * The address the app's own map style goes by in the map library's store. A download reads its
 * style from an address, and the style ships inside the app, so it is put in the store first.
 *
 * The address carries a mark of the style's content. A part of the map kept with one version of
 * the app goes on reading the style it was downloaded with, after an update changes the style.
 * The address is of a kind that never leads anywhere: nothing is asked of it.
 */
internal fun styleAddress(style: ByteArray): String {
    val mark =
        MessageDigest
            .getInstance("SHA-256")
            .digest(style)
            .take(HASH_BYTES)
            .joinToString("") { "%02x".format(it) }
    return "https://style.drawnway.invalid/driving-$mark.json"
}
