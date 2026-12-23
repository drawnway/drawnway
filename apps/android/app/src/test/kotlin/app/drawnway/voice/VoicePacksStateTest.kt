package app.drawnway.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoicePacksStateTest {
    @Test
    fun itIsBusyUntilTheLastTaskEnds() {
        val exportAndDelete = VoicePacksState().started().started()

        val deleted = exportAndDelete.ended(emptyList(), problem = null)

        assertTrue(deleted.busy)
        assertFalse(deleted.ended(emptyList(), problem = null).busy)
    }

    @Test
    fun aTaskThatWentWellDoesNotHideWhyAnotherDidNot() {
        val failed = VoicePacksState().started().started().ended(emptyList(), PackProblem.Failed)

        assertEquals(PackProblem.Failed, failed.ended(emptyList(), problem = null).problem)
    }
}
