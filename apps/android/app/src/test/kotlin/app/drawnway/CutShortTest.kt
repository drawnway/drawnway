package app.drawnway

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CutShortTest {
    private val here = Point(-23.5614, -46.6559)
    private val route = LoadedRoute("Sunday", 1_000.0, 2, listOf(here))

    @Test
    fun aTripEndedOnTheWayIsKeptAsItWas() {
        val cut = UiState(phase = Phase.Driving, route = route, demo = true).cutShort(here)

        assertEquals("Sunday", cut?.name)
        assertEquals(here, cut?.lastSeen)
        assertTrue(cut?.demo == true)
    }

    @Test
    fun outsideATripThereIsNothingToEnd() {
        for (phase in Phase.entries - Phase.Driving) assertNull(UiState(phase = phase, route = route).cutShort(here))
    }
}
