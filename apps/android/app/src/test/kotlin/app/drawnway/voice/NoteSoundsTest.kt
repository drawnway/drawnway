package app.drawnway.voice

import app.drawnway.core.NoteSound
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NoteSoundsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun sounds(vararg found: Pair<String, String>) =
        NoteSounds(folder.root) { route ->
            found.filter { it.first in route.decodeToString() }.map { NoteSound(it.first, it.second.toByteArray()) }
        }

    @Test
    fun `a note left with a voice plays its own file`() {
        val notes = sounds("note-1" to "gate")
        notes.take("note-1".toByteArray(), driven = false)
        val recorded = notes.recordedFor(listOf("note-1"))
        assertEquals("gate", recorded?.files?.single()?.readText())
    }

    @Test
    fun `a sentence of a voice pack and a note without a sound are left to others`() {
        val notes = sounds("note-1" to "gate")
        notes.take("nothing".toByteArray(), driven = false)
        assertNull(notes.recordedFor(listOf("note-1")))
        assertNull(notes.recordedFor(listOf("turn-left", "then")))
        assertNull(notes.recordedFor(emptyList()))
    }

    @Test
    fun `the sounds of the route before go, but not in the middle of a trip`() {
        val notes = sounds("note-1" to "gate", "note-2" to "branch")
        notes.take("note-1".toByteArray(), driven = false)
        notes.take("note-2".toByteArray(), driven = true)
        assertEquals(2, listOf("note-1", "note-2").count { notes.recordedFor(listOf(it)) != null })
        notes.take("note-2".toByteArray(), driven = false)
        assertNull(notes.recordedFor(listOf("note-1")))
    }
}
