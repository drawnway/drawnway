package app.drawnway.nav

import app.drawnway.voice.Recorded
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class SpeakerTest {
    private val whole = Recorded(emptyList())
    private val part = Recorded(emptyList(), whole = false)

    @Test
    fun aFirstInstructionInClipsIsSaidWhenNoEngineCan() {
        assertEquals(Decision.Play, decide(part, EngineState.Failed))
        assertEquals(Decision.Reject, decide(null, EngineState.Failed))
    }

    @Test
    fun anEngineThatIsStartingIsWaitedForUnlessTheClipsSayItAll() {
        assertEquals(Decision.Wait, decide(part, EngineState.Starting))
        assertEquals(Decision.Wait, decide(null, EngineState.Starting))
        assertEquals(Decision.Play, decide(whole, EngineState.Starting))
    }

    @Test
    fun theClipsOfAPartAreForThePromptThatFailedAndNoOther() {
        val spare = Spare("7", "Turn left, then keep right", emptyList())
        assertEquals(spare, spare.insteadOf(failed = "7", playing = "7"))
        assertNull(spare.insteadOf(failed = "7", playing = "8"))
        assertNull(spare.insteadOf(failed = "6", playing = "7"))
        assertNull(spare.insteadOf(failed = "7", playing = null))
        assertNull(null.insteadOf(failed = "7", playing = "7"))
    }

    @Test
    fun theEngineIsHeardOnlyOnTheTryItWasAskedFor() {
        val asked = Attempt("7", byEngine = true)
        assertSame(asked, asked.askedOfEngine("7"))
        assertNull(Attempt("7", byEngine = false).askedOfEngine("7"))
        assertNull(asked.askedOfEngine("8"))
        assertNull(null.askedOfEngine("7"))
    }

    @Test
    fun onlyAPromptWithClipsGivesUpOnAnEngineThatDoesNotStart() {
        assertNotNull(Pending(7uL, "Turn left", "en", part).startLimitMs)
        assertNull(Pending(7uL, "Turn left", "en", null).startLimitMs)
    }
}
