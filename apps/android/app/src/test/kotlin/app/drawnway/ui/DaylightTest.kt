package app.drawnway.ui

import app.drawnway.Preferences
import app.drawnway.ThemeChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DaylightTest {
    private fun darkByDay(
        theme: ThemeChoice,
        saving: Boolean,
        driving: Boolean = true,
    ) = Preferences(theme = theme, saveBattery = saving).isDark(deviceDark = false, night = false, driving = driving)

    @Test
    fun aTripThatSavesTheBatteryIsDarkUnlessLightWasAskedFor() {
        assertTrue(darkByDay(ThemeChoice.Daylight, saving = true))
        assertTrue(darkByDay(ThemeChoice.System, saving = true))
        assertFalse(darkByDay(ThemeChoice.Light, saving = true))
    }

    @Test
    fun withNoTripOrNothingToSaveTheDayIsLight() {
        assertFalse(darkByDay(ThemeChoice.Daylight, saving = true, driving = false))
        assertFalse(darkByDay(ThemeChoice.Daylight, saving = false))
    }

    @Test
    fun theBatterySaverOfTheDeviceCountsAsTheOneOfTheApp() {
        val dark = { theme: ThemeChoice, driving: Boolean ->
            Preferences(theme = theme).isDark(deviceDark = false, night = false, driving = driving, deviceSaving = true)
        }
        assertTrue(dark(ThemeChoice.Daylight, true))
        assertFalse(dark(ThemeChoice.Light, true))
        assertFalse(dark(ThemeChoice.Daylight, false))
    }

    @Test
    fun aTunnelIsDarkOnlyWhereTheAppFollowsTheLightOutside() {
        val inTunnel = { theme: ThemeChoice ->
            Preferences(theme = theme).isDark(deviceDark = false, night = false, driving = true, tunnel = true)
        }
        assertTrue(inTunnel(ThemeChoice.Daylight))
        assertFalse(inTunnel(ThemeChoice.System))
        assertFalse(inTunnel(ThemeChoice.Light))
    }

    @Test
    fun untilAPlaceIsKnownTheDeviceDecides() {
        for (dark in listOf(true, false)) {
            assertEquals(dark, Preferences(theme = ThemeChoice.Daylight).isDark(dark, night = null, driving = true))
        }
    }
}
