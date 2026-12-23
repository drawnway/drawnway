package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LookupConsentTest {
    @Test
    fun nothingMayBeAskedBeforeTheDriverAllowsIt() {
        assertFalse(Preferences().onlineLookups)
    }

    @Test
    fun theAnswerIsKeptAndAnOlderBackupLeavesItAsItWas() {
        val allowed = Preferences(onlineLookups = true)
        assertEquals(allowed, preferencesOf(allowed.toValues()))
        assertTrue(preferencesOf(emptyMap(), kept = allowed).onlineLookups)
    }
}
