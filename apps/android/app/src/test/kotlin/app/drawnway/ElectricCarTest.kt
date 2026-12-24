package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ElectricCarTest {
    private val car =
        ElectricCar(
            on = true,
            measures = mapOf(BatteryMeasure.Capacity to 40.0, BatteryMeasure.Consumption to 15.5, BatteryMeasure.Power to 50.0),
        )

    @Test
    fun theBatteryIsKeptWithTheChoicesOfTheDriver() {
        val chosen = Preferences(electricCar = car)
        assertEquals(chosen, preferencesOf(chosen.toValues()))
        assertTrue(PREFERENCE_KEYS.containsAll(ElectricCar.KEYS))
    }

    @Test
    fun aNumberNoBatteryHasIsNotTaken() {
        val values = car.toValues() + (BatteryMeasure.Capacity.key to "-4")
        assertNull(ElectricCar.of(values, ElectricCar()).measures[BatteryMeasure.Capacity])
    }

    @Test
    fun theRangeIsToldOnlyWithTheWholeBatteryKnown() {
        assertEquals(35.0, car.battery(35)?.nowPercent)
        assertNull(car.copy(on = false).battery(35))
        assertNull(car.with(BatteryMeasure.Power, null).battery(35))
    }
}
