package app.drawnway.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenLayoutTest {
    @Test
    fun thePanelGoesBesideTheMapWhereTheWindowIsLowOrWide() {
        // An upright phone keeps the panel under the map.
        assertFalse(panelBeside(411f, 914f))
        // The same phone on its side has no height for both.
        assertTrue(panelBeside(914f, 411f))
        // A tablet is wide enough either way up, and half of it in split screen is not.
        assertTrue(panelBeside(1280f, 800f))
        assertFalse(panelBeside(800f, 1280f))
        assertFalse(panelBeside(600f, 800f))
        // A window both low and narrow, as a small one in split screen, cannot fit two columns.
        assertFalse(panelBeside(500f, 300f))
    }

    @Test
    fun thePanelBesideTheMapIsAShareOfTheWindowWithinWhatItsButtonsNeed() {
        assertEquals(365.6f, panelWidthDp(914f), 0.01f)
        assertEquals(320f, panelWidthDp(640f), 0.01f)
        assertEquals(420f, panelWidthDp(1280f), 0.01f)
    }
}
