package app.drawnway

import app.drawnway.core.Point
import kotlin.math.cos
import kotlin.math.hypot

/** The side of the road a destination is on, as seen arriving. */
enum class ArrivalSide { Left, Right }

/** Nearer the line than this, a place is on the road as far as a phone can tell. */
private const val ON_ROAD_M = 4.0

/** Farther than this from the end of the route, a place is not what the route arrives at. */
private const val OFF_END_M = 80.0

/** The last piece of the line this long says which way the vehicle arrives. */
private const val HEADING_M = 10.0
private const val METERS_PER_DEGREE = 111_320.0

/**
 * The side [destination] stands on at the end of [line]. Null when it cannot be told: too near
 * the road, too far from the end, straight ahead, or a line too short.
 */
internal fun arrivalSide(
    line: List<Point>,
    destination: Point,
): ArrivalSide? {
    val end = line.lastOrNull() ?: return null
    // Flat around the end of the route, where a few meters are what matters.
    val east = METERS_PER_DEGREE * cos(Math.toRadians(end.lat))

    fun offset(point: Point) = (point.lng - end.lng) * east to (point.lat - end.lat) * METERS_PER_DEGREE

    val (toX, toY) = offset(destination)
    val from = line.asReversed().map(::offset).firstOrNull { (x, y) -> hypot(x, y) >= HEADING_M } ?: return null
    val length = hypot(from.first, from.second)
    // The way of travel runs from that point to the end, which is the origin here.
    val across = (-from.first * toY + from.second * toX) / length
    val told = hypot(toX, toY) <= OFF_END_M && (across >= ON_ROAD_M || across <= -ON_ROAD_M)
    return if (!told) {
        null
    } else if (across > 0) {
        ArrivalSide.Left
    } else {
        ArrivalSide.Right
    }
}

/** The side of the destination of the route driven, when the driver chose one and it can be told. */
internal fun UiState.arrivalSide(): ArrivalSide? {
    val shown = route?.takeIf { it.calculated && !it.reversed } ?: return null
    val destination = planNow()?.destination ?: return null
    return arrivalSide(shown.line, destination.point)
}
