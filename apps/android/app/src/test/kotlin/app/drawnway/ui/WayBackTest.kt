package app.drawnway.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class WayBackTest {
    @Test
    fun `the button is offered only off the route with no path drawn`() {
        assertEquals(WayBackStage.Hidden, wayBackStage(offRoute = false, held = false, asking = false))
        assertEquals(WayBackStage.Hidden, wayBackStage(offRoute = true, held = true, asking = false))
        assertEquals(WayBackStage.Offered, wayBackStage(offRoute = true, held = false, asking = false))
        assertEquals(WayBackStage.Asking, wayBackStage(offRoute = true, held = false, asking = true))
    }
}
