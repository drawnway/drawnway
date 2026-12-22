package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreferenceRestoreTest {
    @Test
    fun aBackupFromBeforeAChoiceExistedLeavesItAsTheDriverHasIt() {
        val off = Preferences(overLockScreen = false)
        assertFalse(preferencesOf(emptyMap(), kept = off).overLockScreen)
        assertTrue(preferencesOf(emptyMap()).overLockScreen)
    }

    @Test
    fun aBackupThatHoldsTheChoiceDecidesIt() {
        val off = Preferences(overLockScreen = false)
        assertTrue(preferencesOf(mapOf("over_lock_screen" to "true"), kept = off).overLockScreen)
        assertFalse(preferencesOf(mapOf("over_lock_screen" to "false")).overLockScreen)
    }

    @Test
    fun breaksAndRaisedBuildingsFromBeforeTheyExistedStayAsTheDriverHasThem() {
        val chosen = Preferences(breakAfterMin = null, buildings = true)
        val restored = preferencesOf(emptyMap(), kept = chosen)
        assertNull(restored.breakAfterMin)
        assertTrue(restored.buildings)
        // A backup that holds them decides them.
        val held = preferencesOf(mapOf("break_after_min" to "180", "buildings_3d" to "false"), kept = chosen)
        assertEquals(180, held.breakAfterMin)
        assertFalse(held.buildings)
    }
}
