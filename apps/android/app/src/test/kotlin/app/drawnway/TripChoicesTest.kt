package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripChoicesTest {
    @Test
    fun theCalendarIsOffAndNoPriceIsKeptUntilTheDriverSaysSo() {
        assertFalse(Preferences().calendarDrives)
        assertNull(Preferences().tripCostPerKmMicros)
        val chosen = Preferences(calendarDrives = true, tripCostPerKmMicros = 500_000)
        assertEquals(chosen, preferencesOf(chosen.toValues()))
        assertTrue(chosen.toValues().keys.all { it in PREFERENCE_KEYS })
    }

    @Test
    fun aBackupNeverTurnsTheCalendarOnOrOff() {
        val held = Preferences(calendarDrives = true, tripCostPerKmMicros = 500_000).toValues()
        assertFalse(restoredOver(Preferences(), held).calendarDrives)
        assertTrue(restoredOver(Preferences(calendarDrives = true), Preferences().toValues()).calendarDrives)
        assertEquals(500_000L, restoredOver(Preferences(), held).tripCostPerKmMicros)
    }

    @Test
    fun anOlderBackupLeavesThePriceAndBadTextIsIgnored() {
        val kept = Preferences(tripCostPerKmMicros = 500_000)
        assertEquals(500_000L, preferencesOf(emptyMap(), kept).tripCostPerKmMicros)
        assertEquals(500_000L, preferencesOf(mapOf("trip_cost_per_km" to "-3"), kept).tripCostPerKmMicros)
    }
}
