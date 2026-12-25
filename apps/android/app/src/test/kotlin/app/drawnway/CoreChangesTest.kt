package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Test

class CoreChangesTest {
    private val before = Preferences(country = "BR")

    private fun told(after: Preferences) = coreChanges(before, after).size

    @Test
    fun theCoreIsToldOfAChoiceItActsOn() {
        assertEquals(1, told(before.copy(speedMarginKph = before.speedMarginKph + 1)))
        assertEquals(1, told(before.copy(tollAlerts = !before.tollAlerts)))
        assertEquals(1, told(before.copy(units = UnitSystem.Imperial)))
        assertEquals(1, told(before.copy(talk = TalkLevel.Less)))
    }

    @Test
    fun theSpeedAlertAndTheBreakAreToldTogether() {
        assertEquals(1, told(before.copy(speedAlertKph = 90)))
        assertEquals(1, told(before.copy(breakAfterMin = null)))
        assertEquals(1, told(before.copy(speedAlertKph = 90, breakAfterMin = null)))
    }

    @Test
    fun nothingIsToldOfAChoiceTheCoreDoesNotSee() {
        assertEquals(0, told(before))
        assertEquals(0, told(before.copy(voiceName = "another")))
        // The units of the country chosen by hand are the same units.
        assertEquals(0, told(before.copy(units = UnitSystem.Metric)))
    }
}
