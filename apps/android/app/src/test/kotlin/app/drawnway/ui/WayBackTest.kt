package app.drawnway.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class WayBackTest {
    @Test
    fun `the button is there when the core offers it and waits while asking`() {
        assertEquals(WayBackStage.Hidden, wayBackStage(offered = false, asking = false))
        assertEquals(WayBackStage.Hidden, wayBackStage(offered = false, asking = true))
        assertEquals(WayBackStage.Offered, wayBackStage(offered = true, asking = false))
        assertEquals(WayBackStage.Asking, wayBackStage(offered = true, asking = true))
    }
}
