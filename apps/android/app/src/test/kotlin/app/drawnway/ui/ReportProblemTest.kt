package app.drawnway.ui

import app.drawnway.core.MapNoteOutcome
import app.drawnway.nav.NoteSending
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportProblemTest {
    @Test
    fun sendIsOfferedAgainOnlyWhenTheNoteIsNotThere() {
        assertEquals(true, null.maySend)
        assertEquals(true, NoteSending.NoConnection.maySend)
        val again = MapNoteOutcome.entries.filter { NoteSending.Answered(it).maySend }
        assertEquals(listOf(MapNoteOutcome.TOO_MANY, MapNoteOutcome.REFUSED), again)
    }

    @Test
    fun `a dialog made again does not offer to send a note that was sent or may have been`() {
        assertFalse(sendingBefore(underWay = false, answered = MapNoteOutcome.SENT).maySend)
        assertFalse(sendingBefore(underWay = true, answered = null).maySend)
        assertTrue(sendingBefore(underWay = false, answered = MapNoteOutcome.REFUSED).maySend)
        assertTrue(sendingBefore(underWay = false, answered = null).maySend)
    }
}
