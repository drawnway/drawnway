package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Test

class PreferencesTest {
    @Test
    fun theRegionOfTheDeviceDecidesTheUnitsUntilTheDriverChooses() {
        assertEquals(UnitSystem.Imperial, Preferences().unitsIn("US"))
        assertEquals(UnitSystem.Imperial, Preferences().unitsIn("gb"))
        assertEquals(UnitSystem.Metric, Preferences().unitsIn("BR"))
        assertEquals(UnitSystem.Metric, Preferences().unitsIn(""))
        assertEquals(UnitSystem.Metric, Preferences(units = UnitSystem.Metric).unitsIn("US"))
        assertEquals(UnitSystem.Imperial, Preferences(units = UnitSystem.Imperial).unitsIn("BR"))
    }
}
