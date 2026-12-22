package app.drawnway

import org.junit.Assert.assertFalse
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
}
