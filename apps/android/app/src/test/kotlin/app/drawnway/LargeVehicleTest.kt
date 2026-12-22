package app.drawnway

import app.drawnway.core.VehicleSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LargeVehicleTest {
    private val sizes =
        mapOf(
            VehicleMeasure.Height to 3.0,
            VehicleMeasure.Width to 2.0,
            VehicleMeasure.Length to 7.0,
            VehicleMeasure.Weight to 4.0,
        )
    private val van = Preferences(largeVehicle = LargeVehicle(on = true, measures = sizes))

    @Test
    fun theSizeIsToldOnlyWhenOnAndComplete() {
        assertEquals(VehicleSize(3.0, 2.0, 7.0, 4.0), van.routeOptions.vehicle)
        assertNull(Preferences().routeOptions.vehicle)
        assertNull(van.largeVehicle.copy(on = false).size)
        assertNull(van.largeVehicle.with(VehicleMeasure.Weight, null).size)
    }

    @Test
    fun theSizeIsKeptAndABackupFromBeforeItLeavesItAlone() {
        assertEquals(van, preferencesOf(van.toValues()))
        assertEquals(van, preferencesOf(emptyMap(), kept = van))
        assertEquals(emptySet<String>(), van.toValues().keys - PREFERENCE_KEYS.toSet())
    }

    @Test
    fun aStoredValueNoVehicleHasIsNotTaken() {
        val restored = preferencesOf(mapOf("large_vehicle" to "true", "large_vehicle_height_m" to "90"))
        assertEquals(LargeVehicle(on = true), restored.largeVehicle)
    }

    @Test
    fun whatIsTypedIsReadInTheUnitsOfTheDriver() {
        val height = VehicleMeasure.Height
        assertEquals(3.2, height.read("3,2", UnitSystem.Metric))
        assertEquals(3.048, height.read("10", UnitSystem.Imperial) ?: 0.0, 0.0001)
        assertEquals(4.5359, VehicleMeasure.Weight.read("10000", UnitSystem.Imperial) ?: 0.0, 0.0001)
        assertNull(height.read("1", UnitSystem.Metric))
        assertNull(height.read("NaN", UnitSystem.Metric))
        assertNull(height.read("tall", UnitSystem.Metric))
    }
}
