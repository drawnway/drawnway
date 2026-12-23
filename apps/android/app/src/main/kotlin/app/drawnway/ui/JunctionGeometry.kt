package app.drawnway.ui

import app.drawnway.core.Point
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot

/** How much of the route to each side of a turn is handed to the core with the map roads. */
private const val WINDOW_M = 90.0

/** How far around that stretch map roads are collected. */
private const val MARGIN_M = 60.0
private const val METERS_PER_DEGREE = 111_195.0
private const val MIN_LONGITUDE_SCALE = 0.01
private const val HALF_TURN_DEG = 180.0

/**
 * The stretch of the route around a turn: how far along it each point of [line] is, and where on
 * it the turn is. The distances are those of the full route. [line] has fewer points and is
 * shorter, so measuring it again would place the turn elsewhere.
 */
internal class RouteWindow(
    val line: List<Point>,
    val along: List<Double>,
    val atM: Double,
)

/** [along] says how far along the route each point of [line] is. Null when they do not match. */
internal fun routeWindow(
    line: List<Point>,
    along: List<Double>,
    turnM: Double,
): RouteWindow? {
    if (line.size < 2 || along.size != line.size) return null
    // One point beyond each side of the window: a straight stretch can have them far apart.
    val first = (lastUpTo(along, turnM - WINDOW_M)).coerceAtLeast(0)
    val last = (lastUpTo(along, turnM + WINDOW_M) + 1).coerceAtMost(line.lastIndex)
    if (last <= first) return null
    val start = along[first]
    return RouteWindow(line.subList(first, last + 1), along.subList(first, last + 1).map { it - start }, turnM - start)
}

private fun lastUpTo(
    along: List<Double>,
    meters: Double,
): Int {
    val found = along.binarySearch(meters)
    return if (found >= 0) found else -found - 2
}

internal class GeoBox(
    private val south: Double,
    private val west: Double,
    private val north: Double,
    private val east: Double,
) {
    /** Whether the box of the segment from [a] to [b] touches this one. A long segment can cross it with both ends outside. */
    fun touches(
        a: Point,
        b: Point,
    ): Boolean =
        maxOf(a.lat, b.lat) >= south && minOf(a.lat, b.lat) <= north &&
            maxOf(a.lng, b.lng) >= west && minOf(a.lng, b.lng) <= east
}

/** The box around [points], which must not be empty, with a margin for the roads that meet there. */
internal fun boxAround(
    points: List<Point>,
    marginM: Double = MARGIN_M,
): GeoBox {
    val south = points.minOf { it.lat }
    val north = points.maxOf { it.lat }
    val lat = marginM / METERS_PER_DEGREE
    val lng = lat / cos(south * PI / HALF_TURN_DEG).let { maxOf(abs(it), MIN_LONGITUDE_SCALE) }
    return GeoBox(south - lat, points.minOf { it.lng } - lng, north + lat, points.maxOf { it.lng } + lng)
}

/** The runs of [road] that pass through [box]. A map road can be kilometers long. */
internal fun roadRuns(
    road: List<Point>,
    box: GeoBox,
): List<List<Point>> {
    val runs = mutableListOf<List<Point>>()
    var run = mutableListOf<Point>()
    for (index in 1 until road.size) {
        val from = road[index - 1]
        val to = road[index]
        if (box.touches(from, to)) {
            if (run.isEmpty()) run.add(from)
            run.add(to)
        } else if (run.isNotEmpty()) {
            runs.add(run)
            run = mutableListOf()
        }
    }
    if (run.isNotEmpty()) runs.add(run)
    return runs
}

/** Meters to the east and to the north of [from]. */
internal fun metersFrom(
    from: Point,
    to: Point,
): Pair<Double, Double> =
    (to.lng - from.lng) * METERS_PER_DEGREE * cos(from.lat * PI / HALF_TURN_DEG) to (to.lat - from.lat) * METERS_PER_DEGREE

/** How far [point] is from the nearest place between [from] and [to], in meters. */
internal fun metersToStretch(
    point: Point,
    from: Point,
    to: Point,
): Double {
    val (startX, startY) = metersFrom(point, from)
    val (endX, endY) = metersFrom(point, to)
    val acrossX = endX - startX
    val acrossY = endY - startY
    val square = acrossX * acrossX + acrossY * acrossY
    val share = if (square > 0.0) (-(startX * acrossX + startY * acrossY) / square).coerceIn(0.0, 1.0) else 0.0
    return hypot(startX + share * acrossX, startY + share * acrossY)
}

/** The line of the window cut at [endM] along it. */
internal fun RouteWindow.upTo(endM: Double): List<Point> {
    val last = lastUpTo(along, endM).coerceAtLeast(0)
    val kept = line.subList(0, last + 1)
    return if (last == line.lastIndex) kept else kept + pointAlong(endM)
}

internal fun RouteWindow.pointAlong(meters: Double): Point {
    val last = lastUpTo(along, meters).coerceAtLeast(0)
    if (last == line.lastIndex) return line[last]
    val (from, to) = line[last] to line[last + 1]
    val length = along[last + 1] - along[last]
    val share = if (length > 0) ((meters - along[last]) / length).coerceIn(0.0, 1.0) else 0.0
    return Point(from.lat + (to.lat - from.lat) * share, from.lng + (to.lng - from.lng) * share)
}
