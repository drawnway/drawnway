package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Test

class PreferencesTest {
    @Test
    fun theRegionOfTheDeviceDecidesTheUnitsUntilTheDriverChooses() {
        assertEquals(UnitSystem.Imperial, Preferences(country = "US").unitsInUse)
        assertEquals(UnitSystem.Imperial, Preferences(country = "gb").unitsInUse)
        assertEquals(UnitSystem.Metric, Preferences(country = "BR").unitsInUse)
        assertEquals(UnitSystem.Metric, Preferences(country = "").unitsInUse)
        assertEquals(UnitSystem.Metric, Preferences(units = UnitSystem.Metric, country = "US").unitsInUse)
        assertEquals(UnitSystem.Imperial, Preferences(units = UnitSystem.Imperial, country = "BR").unitsInUse)
    }
}
