package app.drawnway

import app.drawnway.core.Plug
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

    @Test
    fun thePlugsTheReserveAndWhatWasLearnedAreKept() {
        val chosen = car.copy(reservePercent = 25, outsideC = -5, plugs = setOf(Plug.CCS2), leastKw = 50.0).learn(1.25)
        assertEquals(chosen, preferencesOf(Preferences(electricCar = chosen).toValues()).electricCar)
        val battery = chosen.battery(60)
        assertEquals(25.0, battery?.reservePercent)
        assertEquals(listOf(1.25), battery?.learned)
    }

    @Test
    fun onlyTheLastTripsAreKept() {
        val learned = (1..12).fold(car) { kept, trip -> kept.learn(1.0 + trip / 100.0) }.learned
        assertEquals(10, learned.size)
        assertEquals(1.12, learned.last(), 1e-9)
    }
}
