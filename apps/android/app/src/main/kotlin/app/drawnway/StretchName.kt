package app.drawnway

import app.drawnway.core.Point

/** A named line of the map this near a road is that road, and not the one beside it. */
internal const val SAME_ROAD_M = 12.0

/** Where along a stretch the name is read: clear of both ends, which are often at a corner. */
private val READ_AT = listOf(0.25, 0.5, 0.75)
private const val AGREEING = 2

/**
 * The name of the road a [stretch] follows, by what [nameAt] reads along it. The driver's finger can be nearer a
 * road with a name than the one marked has none, and a stretch under the name of another road is never found on a
 * route. Null for a road with no name, which is found by where it lies.
 */
internal fun nameAlong(
    stretch: List<Point>,
    nameAt: (Point) -> String?,
): String? =
    READ_AT
        .mapNotNull { pointAlong(stretch, it)?.let(nameAt) }
        .groupingBy { it }
        .eachCount()
        .entries
        .firstOrNull { it.value >= AGREEING }
        ?.key

private fun pointAlong(
    line: List<Point>,
    share: Double,
): Point? {
    var left = line.zipWithNext(::metersBetween).sum() * share
    for ((from, to) in line.zipWithNext()) {
        val length = metersBetween(from, to)
        if (length > 0 && left <= length) {
            val part = left / length
            return Point(lat = from.lat + (to.lat - from.lat) * part, lng = from.lng + (to.lng - from.lng) * part)
        }
        left -= length
    }
    return line.lastOrNull()
}
