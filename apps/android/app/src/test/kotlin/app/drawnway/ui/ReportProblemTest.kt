package app.drawnway.ui

import app.drawnway.core.MapNoteOutcome
import app.drawnway.nav.NoteSending
import org.junit.Assert.assertEquals
import org.junit.Test

class ReportProblemTest {
    @Test
    fun sendIsOfferedAgainOnlyWhenTheNoteIsNotThere() {
        assertEquals(true, null.maySend)
        assertEquals(true, NoteSending.NoConnection.maySend)
        val again = MapNoteOutcome.entries.filter { NoteSending.Answered(it).maySend }
        assertEquals(listOf(MapNoteOutcome.TOO_MANY, MapNoteOutcome.REFUSED), again)
    }
}
