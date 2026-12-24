package app.drawnway

import app.drawnway.core.Point
import kotlin.math.cos
import kotlin.math.hypot

/** The leg a finger at [at] is on, when one passes [within] meters of it. */
internal fun Trace.legNear(
    at: Point,
    within: Double,
): Int? {
    // Flat ground is close enough for the few meters a finger covers.
    val east = METERS_A_DEGREE * cos(Math.toRadians(at.lat))
    val near = { from: Point, to: Point ->
        awayFrom(
            (from.lng - at.lng) * east,
            (from.lat - at.lat) * METERS_A_DEGREE,
            (to.lng - at.lng) * east,
            (to.lat - at.lat) * METERS_A_DEGREE,
        )
    }
    return legs.indices
        .map { index -> index to legLine(index).zipWithNext(near).min() }
        .filter { it.second <= within }
        .minByOrNull { it.second }
        ?.first
}

/** How far the line between two places passes from where both are measured from. */
private fun awayFrom(
    fromX: Double,
    fromY: Double,
    toX: Double,
    toY: Double,
): Double {
    val wide = toX - fromX
    val high = toY - fromY
    val length = wide * wide + high * high
    val along = if (length == 0.0) 0.0 else (-(fromX * wide + fromY * high) / length).coerceIn(0.0, 1.0)
    return hypot(fromX + along * wide, fromY + along * high)
}

private const val METERS_A_DEGREE = 111_320.0
