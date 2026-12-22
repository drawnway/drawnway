package app.drawnway

import app.drawnway.core.MapArea
import java.security.MessageDigest

private const val MARK_VERSION = "1"
private const val DONE = "done"
private const val PART = "part"
private const val MARK_LINES = 5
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
    /** The addresses the map style reads from, as [styleSources] gives them, when it was downloaded. */
    val source: String,
    /** False from the start of a download until its last tile. A part left so is half a map. */
    val done: Boolean,
)

internal fun encodeKept(mark: KeptMark): ByteArray {
    val area = mark.area
    val edges = listOf(area.south, area.west, area.north, area.east).joinToString(",")
    // The name comes last and whole, whatever it holds, but on one line.
    val name = mark.name.replace(LINE, ' ')
    val source = mark.source.replace(LINE, ' ')
    return listOf(MARK_VERSION, if (mark.done) DONE else PART, edges, source, name).joinToString(LINE.toString()).encodeToByteArray()
}

/** The mark on a kept part, or null when the app did not write it or cannot read it. */
internal fun decodeKept(bytes: ByteArray): KeptMark? {
    val lines = bytes.decodeToString().split(LINE, limit = MARK_LINES)
    if (lines.size != MARK_LINES) return null
    val (version, state, box, source, name) = lines
    val edges = box.split(',').mapNotNull(String::toDoubleOrNull)
    if (version != MARK_VERSION || edges.size != EDGES) return null
    val (south, west, north, east) = edges
    return KeptMark(name, MapArea(south, west, north, east), source, state == DONE)
}

/** What becomes of the parts found in the map library's store. */
internal class Found<T>(
    /** Whole parts, to list. */
    val shown: List<Pair<T, KeptMark>>,
    /** Parts to remove. */
    val gone: List<T>,
    /** Whether a download was cut short, by the app closing under it. */
    val cutShort: Boolean,
)

/**
 * Sorts the parts in the store. One cut short is half a map: it goes. One downloaded for other
 * map addresses than the style reads from now stays, since it is all there is offline, until a
 * part of the same box is kept for the addresses of now.
 */
internal fun <T> sortFound(
    parts: List<Pair<T, KeptMark?>>,
    source: String,
): Found<T> {
    val (whole, unfinished) = parts.partition { (_, mark) -> mark?.done == true }
    val renewed = whole.mapNotNullTo(HashSet()) { (_, mark) -> mark?.takeIf { it.source == source }?.area }
    val (replaced, kept) = whole.partition { (_, mark) -> mark != null && mark.source != source && mark.area in renewed }
    return Found(
        shown = kept.mapNotNull { (part, mark) -> mark?.let { part to it } },
        gone = (unfinished + replaced).map { it.first },
        cutShort = unfinished.isNotEmpty(),
    )
}

private val ADDRESS = Regex(""""(https?://[^"]+)"""")

/**
 * A mark of every address a map style reads from: tiles, fonts and icons. A part of the map is
 * made of what those addresses gave. A style that changes only how the map looks keeps its mark,
 * so the maps people downloaded stay good and the shared server is not asked for them again.
 */
internal fun styleSources(style: ByteArray): String {
    val addresses =
        ADDRESS
            .findAll(style.decodeToString())
            .map { it.groupValues[1] }
            .distinct()
            .sorted()
            .joinToString(" ")
    return hashOf(addresses.encodeToByteArray())
}

/**
 * The address the app's own map style goes by in the map library's store. A download reads its
 * style from an address, and the style ships inside the app, so it is put in the store first.
 *
 * The address carries a mark of the style's content. A part of the map kept with one version of
 * the app goes on reading the style it was downloaded with, after an update changes the style.
 * The address is of a kind that never leads anywhere: nothing is asked of it.
 */
internal fun styleAddress(style: ByteArray): String = "https://style.drawnway.invalid/driving-${hashOf(style)}.json"

private fun hashOf(bytes: ByteArray): String =
    MessageDigest
        .getInstance("SHA-256")
        .digest(bytes)
        .take(HASH_BYTES)
        .joinToString("") { "%02x".format(it) }
