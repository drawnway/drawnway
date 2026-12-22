package app.drawnway.nav

import app.drawnway.voice.Recorded
import org.junit.Assert.assertEquals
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
}
