package app.drawnway.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaRowTest {
    @Test
    fun theButtonsComeWithTheFirstMusicAndStayWhenItStops() {
        // Silence before any music is no reason for buttons.
        assertEquals(Music.Absent, Music.Absent.after(playing = false))
        assertEquals(Music.Playing, Music.Absent.after(playing = true))
        // Stopped, it can be taken up again from the same place.
        assertEquals(Music.Held, Music.Playing.after(playing = false))
        assertEquals(Music.Held, Music.Held.after(playing = false))
        assertEquals(Music.Playing, Music.Held.after(playing = true))
    }
}
