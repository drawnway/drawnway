package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LookupConsentTest {
    @Test
    fun aBackupAgreesToNothingOnThisDevice() {
        val elsewhere = Preferences(onlineLookups = true, phoneVoice = true, flatMap = true).toValues()
        val restored = restoredOver(Preferences(onlineLookups = false, phoneVoice = false), elsewhere)
        assertEquals(listOf(false, false, true), with(restored) { listOf(onlineLookups, phoneVoice, flatMap) })
        assertTrue(restoredOver(Preferences(phoneVoice = true), Preferences().toValues()).phoneVoice)
        assertFalse(restoredOver(Preferences(learnTrips = false), Preferences().toValues()).learnTrips)
    }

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
