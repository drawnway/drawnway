package app.drawnway.ui

import app.drawnway.core.Point
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** A road of the map near a junction. */
internal class MapRoad(
    val line: List<Point>,
    /** One of the wide ones, and not a ramp. */
    val major: Boolean,
    /** How far above the ground it is, by the levels of the map. */
    val level: Int,
)

/** A place on the picture, in meters from the junction: to the right, and down. */
internal data class Spot(
    val x: Float,
    val y: Float,
)

internal class PictureRoad(
    val line: List<Spot>,
    val major: Boolean,
    /** It meets the route at the junction. Others only pass by, or over it on a bridge. */
    val joined: Boolean,
)

/** A junction from above, turned so that the driver comes in from below. */
internal class JunctionPicture(
    /** The roads of one height together, in the order they are drawn: those that meet the route last, the highest after the lower. */
    val layers: List<List<PictureRoad>>,
    val route: List<Spot>,
    /** Where the route goes after that, as far as the map was read. */
    val beyond: List<Spot>,
)

/** How far before the junction the way in is read, past any rounding of the corner. */
private const val WAY_IN_M = 35.0

/** The route goes on this far past the junction, where its arrow is. */
private const val WAY_OUT_M = 42.0

/** A road this near the route, this close to the junction, meets it there. */
private const val JOINED_M = 4f
private const val JOINED_BEFORE_M = 30
private const val JOINED_AFTER_M = 25
private const val JOINED_STEP_M = 5

internal fun junctionPicture(
    window: RouteWindow,
    roads: List<MapRoad>,
): JunctionPicture {
    val center = window.pointAlong(window.atM)
    val before = window.pointAlong(window.atM - WAY_IN_M)
    val (east, north) = metersFrom(center, before)
    // The way in points up: what is behind the driver is straight below.
    val heading = atan2(-east, -north)

    fun spot(point: Point): Spot {
        val (x, y) = metersFrom(center, point)
        return Spot(
            (x * cos(heading) - y * sin(heading)).toFloat(),
            -(x * sin(heading) + y * cos(heading)).toFloat(),
        )
    }
    val meeting =
        (-JOINED_BEFORE_M..JOINED_AFTER_M step JOINED_STEP_M).map { spot(window.pointAlong(window.atM + it)) }
    val lines = roads.map { road -> road.line.map(::spot) }
    // The route is as high as the roads it runs along.
    val levels =
        roads.indices
            .filter { lines[it].runsAlong(meeting) }
            .map { roads[it].level }
            .toSet()
    val layers =
        roads.indices
            .groupBy { index ->
                val (road, line) = roads[index] to lines[index]
                // A road that ends on the route meets it. One that goes on across it may be a bridge.
                val ends = listOf(line.first(), line.last()).any { it.isOn(meeting) }
                Layer(joined = ends || (road.level in levels && line.touches(meeting)), road.level)
            }.toSortedMap(compareBy({ it.joined }, { it.level }))
            .map { (layer, members) ->
                members.map { PictureRoad(lines[it], roads[it].major, layer.joined) }.sortedBy { it.major }
            }
    val out = window.atM + WAY_OUT_M
    val beyond = listOf(window.pointAlong(out)) + window.line.filterIndexed { index, _ -> window.along[index] > out }
    return JunctionPicture(layers, window.upTo(out).map(::spot), beyond.map(::spot))
}

private data class Layer(
    val joined: Boolean,
    val level: Int,
)

/** Whether most of [route] lies on this road. */
private fun List<Spot>.runsAlong(route: List<Spot>): Boolean = route.count { it.isOn(this) } * 2 >= route.size

/** Whether two lines cross, or come as near as a map drawn in two pieces leaves them. */
private fun List<Spot>.touches(other: List<Spot>): Boolean =
    any { it.isOn(other) } || other.any { it.isOn(this) } ||
        zipWithNext().any { (a, b) -> other.zipWithNext().any { (c, d) -> crosses(a, b, c, d) } }

private fun crosses(
    a: Spot,
    b: Spot,
    c: Spot,
    d: Spot,
): Boolean = side(a, b, c) * side(a, b, d) < 0 && side(c, d, a) * side(c, d, b) < 0

/** On which side of the line from [a] to [b] a spot is, by its sign. */
private fun side(
    a: Spot,
    b: Spot,
    spot: Spot,
): Float = (b.x - a.x) * (spot.y - a.y) - (b.y - a.y) * (spot.x - a.x)

private fun Spot.isOn(line: List<Spot>): Boolean = line.zipWithNext().any { (from, to) -> distanceTo(from, to) <= JOINED_M }

private fun Spot.distanceTo(
    from: Spot,
    to: Spot,
): Float {
    val (dx, dy) = to.x - from.x to to.y - from.y
    val length = dx * dx + dy * dy
    val share = if (length > 0) (((x - from.x) * dx + (y - from.y) * dy) / length).coerceIn(0f, 1f) else 0f
    return hypot(x - from.x - share * dx, y - from.y - share * dy)
}
