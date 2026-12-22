package app.drawnway

import app.drawnway.core.MapArea
import java.security.MessageDigest

private const val MARK_VERSION = "1"

/** A part of a route's map says whose it is, in one line more. */
private const val ROUTE_MARK_VERSION = "2"
private const val ROUTE_LINE = 4
private const val ROUTE_FIELDS = 5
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
    /** Set on a part of a route's map. */
    val route: RoutePiece? = null,
)

/**
 * What a part of a route's map says of the route: how far the parts kept up to this one reach.
 * Written on the part, so it goes when the part goes and never disagrees with the store.
 */
data class RoutePiece(
    val routeId: String,
    val keptAtMs: Long,
    val coveredMeters: Double,
    val totalMeters: Double,
    /** Whether with this part the whole route has its map. */
    val whole: Boolean,
)

internal fun encodeKept(mark: KeptMark): ByteArray {
    val area = mark.area
    val edges = listOf(area.south, area.west, area.north, area.east).joinToString(",")
    // The name comes last and whole, whatever it holds, but on one line.
    val name = mark.name.replace(LINE, ' ')
    val source = mark.source.replace(LINE, ' ')
    val piece = mark.route?.run { listOf(routeId, keptAtMs, coveredMeters, totalMeters, whole).joinToString(",") }
    val version = if (piece == null) MARK_VERSION else ROUTE_MARK_VERSION
    val state = if (mark.done) DONE else PART
    return listOfNotNull(version, state, edges, source, piece, name).joinToString(LINE.toString()).encodeToByteArray()
}

/** The mark on a kept part, or null when the app did not write it or cannot read it. */
internal fun decodeKept(bytes: ByteArray): KeptMark? {
    val text = bytes.decodeToString()
    return when (text.substringBefore(LINE)) {
        MARK_VERSION -> {
            markOf(text.split(LINE, limit = MARK_LINES), null)
        }

        ROUTE_MARK_VERSION -> {
            val lines = text.split(LINE, limit = MARK_LINES + 1)
            lines.getOrNull(ROUTE_LINE)?.let(::pieceOf)?.let { piece ->
                markOf(lines.filterIndexed { index, _ -> index != ROUTE_LINE }, piece)
            }
        }

        else -> {
            null
        }
    }
}

private fun markOf(
    lines: List<String>,
    piece: RoutePiece?,
): KeptMark? {
    if (lines.size != MARK_LINES) return null
    val (_, state, box, source, name) = lines
    val edges = box.split(',').mapNotNull(String::toDoubleOrNull)
    return edges.takeIf { it.size == EDGES }?.let { (south, west, north, east) ->
        KeptMark(name, MapArea(south, west, north, east), source, state == DONE, piece)
    }
}

private fun pieceOf(line: String): RoutePiece? {
    val fields = line.split(',')
    if (fields.size != ROUTE_FIELDS) return null
    val (id, keptText, coveredText, totalText, whole) = fields
    val kept = keptText.toLongOrNull()
    val covered = coveredText.toDoubleOrNull()
    val total = totalText.toDoubleOrNull()
    return if (kept == null || covered == null || total == null) null else RoutePiece(id, kept, covered, total, whole.toBoolean())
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
