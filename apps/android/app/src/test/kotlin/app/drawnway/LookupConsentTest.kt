package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LookupConsentTest {
    @Test
    fun noRouteLineIsSentByItselfBeforeTheDriverAllowsIt() {
        assertFalse(Preferences().wantsRoadData())
        assertFalse(Preferences().wantsRoadMarks())
    }

    @Test
    fun allowingTurnsOnWhatTheSwitchesAskFor() {
        val allowed = Preferences(onlineLookups = true)
        assertTrue(allowed.wantsRoadData())
        assertTrue(allowed.wantsRoadMarks())
        assertFalse(allowed.copy(roadMarks = false).wantsRoadMarks())
    }

    @Test
    fun theAnswerIsKeptAndAnOlderBackupLeavesItAsItWas() {
        val allowed = Preferences(onlineLookups = true)
        assertEquals(allowed, preferencesOf(allowed.toValues()))
        assertTrue(preferencesOf(emptyMap(), kept = allowed).onlineLookups)
    }
}
