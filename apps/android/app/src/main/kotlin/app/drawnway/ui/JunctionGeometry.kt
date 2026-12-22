package app.drawnway.ui

import app.drawnway.core.Point
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** How much of the route to each side of a turn is handed to the core with the map roads. */
private const val WINDOW_M = 60.0

/** How far around that stretch map roads are collected. */
private const val MARGIN_M = 60.0
private const val METERS_PER_DEGREE = 111_195.0
private const val MIN_LONGITUDE_SCALE = 0.01
private const val HALF_TURN_DEG = 180.0

/** The stretch of the route around a turn, and where on it the turn is. */
internal class RouteWindow(
    val line: List<Point>,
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
    return RouteWindow(line.subList(first, last + 1), turnM - along[first])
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
internal fun boxAround(points: List<Point>): GeoBox {
    val south = points.minOf { it.lat }
    val north = points.maxOf { it.lat }
    val lat = MARGIN_M / METERS_PER_DEGREE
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

/** Where a road at [turnDeg] from straight ahead ends on a picture, as a share of [radius] from the node. Up is negative. */
internal fun branchOffset(
    turnDeg: Double,
    radius: Float,
): Pair<Float, Float> {
    val angle = turnDeg * PI / HALF_TURN_DEG
    return (sin(angle) * radius).toFloat() to (-cos(angle) * radius).toFloat()
}
