package app.drawnway.car

import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.Maneuver
import app.drawnway.core.DistanceUnit
import app.drawnway.core.ShownDistance
import app.drawnway.core.Sign
import org.junit.Assert.assertEquals
import org.junit.Test

class CarManeuverTest {
    @Test
    fun turnsKeepTheirSide() {
        assertEquals(Maneuver.TYPE_TURN_NORMAL_LEFT, maneuverType(Sign.LEFT))
        assertEquals(Maneuver.TYPE_TURN_NORMAL_RIGHT, maneuverType(Sign.RIGHT))
        assertEquals(Maneuver.TYPE_DESTINATION, maneuverType(Sign.STOP))
    }

    @Test
    fun aTurnWithNoKnownSideIsNotGuessed() {
        for (sign in listOf(Sign.U_TURN, Sign.RAMP, Sign.EXIT, Sign.ROUNDABOUT)) assertEquals(Maneuver.TYPE_UNKNOWN, maneuverType(sign))
    }

    @Test
    fun theDistanceKeepsTheUnitAndTheDecimalTheCoreChose() {
        assertEquals(Distance.UNIT_KILOMETERS_P1, carUnit(ShownDistance(1.2, 1u, DistanceUnit.KILOMETERS)))
        assertEquals(Distance.UNIT_KILOMETERS, carUnit(ShownDistance(12.0, 0u, DistanceUnit.KILOMETERS)))
        assertEquals(Distance.UNIT_MILES_P1, carUnit(ShownDistance(0.5, 1u, DistanceUnit.MILES)))
        assertEquals(Distance.UNIT_FEET, carUnit(ShownDistance(300.0, 0u, DistanceUnit.FEET)))
    }
}
