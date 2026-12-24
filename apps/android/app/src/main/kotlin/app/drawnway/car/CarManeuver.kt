package app.drawnway.car

import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.Maneuver
import app.drawnway.core.DistanceUnit
import app.drawnway.core.ShownDistance
import app.drawnway.core.Sign

/**
 * The turn as the cluster and head-up displays know it. A sign that does not say on which side
 * the turn is, as a ramp, an exit or a roundabout, stays unknown: a guess could be wrong in
 * countries that drive on the other side. Its picture still says what it is.
 */
internal fun maneuverType(sign: Sign): Int =
    when (sign) {
        Sign.DEPART -> Maneuver.TYPE_DEPART
        Sign.STRAIGHT, Sign.KEEP_MIDDLE -> Maneuver.TYPE_STRAIGHT
        Sign.U_TURN -> Maneuver.TYPE_U_TURN_LEFT
        Sign.SHARP_LEFT -> Maneuver.TYPE_TURN_SHARP_LEFT
        Sign.LEFT -> Maneuver.TYPE_TURN_NORMAL_LEFT
        Sign.SLIGHT_LEFT -> Maneuver.TYPE_TURN_SLIGHT_LEFT
        Sign.KEEP_LEFT -> Maneuver.TYPE_KEEP_LEFT
        Sign.SLIGHT_RIGHT -> Maneuver.TYPE_TURN_SLIGHT_RIGHT
        Sign.RIGHT -> Maneuver.TYPE_TURN_NORMAL_RIGHT
        Sign.SHARP_RIGHT -> Maneuver.TYPE_TURN_SHARP_RIGHT
        Sign.KEEP_RIGHT -> Maneuver.TYPE_KEEP_RIGHT
        Sign.MERGE -> Maneuver.TYPE_MERGE_SIDE_UNSPECIFIED
        Sign.ARRIVE, Sign.STOP -> Maneuver.TYPE_DESTINATION
        Sign.RAMP, Sign.EXIT, Sign.ROUNDABOUT -> Maneuver.TYPE_UNKNOWN
    }

/** The unit of the car library for a distance the core has already rounded. */
internal fun carUnit(distance: ShownDistance): Int {
    val tenths = distance.decimals.toInt() > 0
    return when (distance.unit) {
        DistanceUnit.METERS -> Distance.UNIT_METERS
        DistanceUnit.FEET -> Distance.UNIT_FEET
        DistanceUnit.KILOMETERS -> if (tenths) Distance.UNIT_KILOMETERS_P1 else Distance.UNIT_KILOMETERS
        DistanceUnit.MILES -> if (tenths) Distance.UNIT_MILES_P1 else Distance.UNIT_MILES
    }
}
