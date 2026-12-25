package app.drawnway

import app.drawnway.core.Point
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot

/** The most spots a plan avoids. The core asks the route service for no more. */
internal const val MAX_AVOIDED = 10

/** How near the route line a long press has to land to mean the road under it. */
internal const val AVOID_REACH_M = 40.0

/** A kept spot this near an end or a stop is left out: avoided, its own street could not be reached. */
private const val END_CLEAR_M = 100.0

/** How far from the straight line a kept spot still counts for a route: a share of its length, bounded. */
private const val MIN_CORRIDOR_M = 5_000.0
private const val MAX_CORRIDOR_M = 50_000.0
private const val CORRIDOR_SHARE = 4

/** How near a saved place, or a road on the map, has to be to lend a spot its name. */
internal const val NAME_REACH_M = 30.0

private const val METERS_PER_DEGREE = 111_195.0
private const val TURN_DEG = 360.0
private const val HALF_TURN_DEG = 180.0

/** The spots with one more, or null when there is no room for it or it is there already. */
internal fun withAvoided(
    avoided: List<Point>,
    spot: Point,
): List<Point>? = if (avoided.size < MAX_AVOIDED && spot !in avoided) avoided + spot else null

internal fun withoutAvoided(
    avoided: List<Point>,
    index: Int,
): List<Point>? = if (index in avoided.indices) avoided.filterIndexed { at, _ -> at != index } else null

/** Whether a road can be avoided now: on a calculated route looked at before the start. */
internal fun UiState.canAvoid(): Boolean {
    val plan = planNow() ?: return false
    val previewed = plan.choosing && phase == Phase.Idle
    val opened = phase == Phase.Ready && route?.calculated == true
    return (previewed || opened) && !findingRoad && plan.avoided.size < MAX_AVOIDED
}

/** The spots to mark on the map. */
internal fun UiState.avoidedOnMap(): List<Point> = planNow()?.avoided.orEmpty()

/**
 * The point of [line] nearest to [spot], or null when the line is further than [withinM] from
 * it. The point on the line is what gets avoided, so that a press beside the route does not
 * close the street next to it.
 */
internal fun nearestOnLine(
    line: List<Point>,
    spot: Point,
    withinM: Double = AVOID_REACH_M,
): Point? {
    // Flat around the spot, which holds over the few meters that matter here.
    val eastScale = METERS_PER_DEGREE * cos(spot.lat * PI / HALF_TURN_DEG)
    var best: Point? = null
    var bestM = withinM
    for (i in 1 until line.size) {
        val from = line[i - 1]
        val to = line[i]
        val ax = turn(from.lng - spot.lng) * eastScale
        val ay = (from.lat - spot.lat) * METERS_PER_DEGREE
        val dx = turn(to.lng - from.lng) * eastScale
        val dy = (to.lat - from.lat) * METERS_PER_DEGREE
        val square = dx * dx + dy * dy
        val part = if (square > 0.0) (-(ax * dx + ay * dy) / square).coerceIn(0.0, 1.0) else 0.0
        val awayM = hypot(ax + part * dx, ay + part * dy)
        if (awayM <= bestM) {
            bestM = awayM
            best = Point(from.lat + part * (to.lat - from.lat), turn(from.lng + part * turn(to.lng - from.lng)))
        }
    }
    return best
}

/**
 * The spots one route request avoids: the plan's [own] first, then the [kept] ones near the
 * [way], which is the straight line from the start through the stops to the destination, the
 * nearest first. A spot far from it is not sent at all.
 */
internal fun spotsToAvoid(
    own: List<Point>,
    kept: List<Point>,
    way: List<Point>,
): List<Point> {
    val corridorM = corridorOf(way)
    val near =
        kept
            .filter { spot -> own.none { metersBetween(it, spot) <= AVOID_REACH_M } && way.none { metersBetween(it, spot) <= END_CLEAR_M } }
            .mapNotNull { spot -> nearestOnLine(way, spot, corridorM)?.let { spot to metersBetween(spot, it) } }
            .sortedBy { it.second }
            .map { it.first }
    return (own + near).take(MAX_AVOIDED)
}

/** How far to the side of the straight [way] a road can still be on the route. */
internal fun corridorOf(way: List<Point>): Double =
    (way.zipWithNext(::metersBetween).sum() / CORRIDOR_SHARE).coerceIn(MIN_CORRIDOR_M, MAX_CORRIDOR_M)

/** The name of a saved or recent place at [spot]. */
internal fun placeNameAt(
    places: List<PlacePin>,
    spot: Point,
): String? = places.firstOrNull { it.name != null && metersBetween(it.point, spot) <= NAME_REACH_M }?.name

/** The name of the road nearest [spot], from the named lines of the map. */
internal fun nearestRoadName(
    roads: List<Pair<String, List<Point>>>,
    spot: Point,
    reachM: Double = NAME_REACH_M,
): String? =
    roads
        .mapNotNull { (name, line) -> nearestOnLine(line, spot, reachM)?.let { name to metersBetween(spot, it) } }
        .minByOrNull { it.second }
        ?.first

internal fun metersBetween(
    from: Point,
    to: Point,
): Double {
    val east = turn(to.lng - from.lng) * cos(from.lat * PI / HALF_TURN_DEG)
    return hypot(east, to.lat - from.lat) * METERS_PER_DEGREE
}

/** A difference of longitudes, or a longitude, taken the short way round the globe. */
private fun turn(degrees: Double): Double =
    when {
        degrees > HALF_TURN_DEG -> degrees - TURN_DEG
        degrees < -HALF_TURN_DEG -> degrees + TURN_DEG
        else -> degrees
    }
