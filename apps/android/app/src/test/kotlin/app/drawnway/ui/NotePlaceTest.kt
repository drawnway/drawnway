package app.drawnway.ui

import app.drawnway.LoadedRoute
import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotePlaceTest {
    private val route =
        LoadedRoute(
            name = "Coast road",
            lengthMeters = 200.0,
            turns = 0,
            line = listOf(Point(0.0, 0.0), Point(0.0, 0.0018)),
            along = listOf(0.0, 200.0),
            id = "a",
        )

    @Test
    fun onlyARouteWithAFileOfItsOwnTakesNotes() {
        assertTrue(route.takesNotes())
        assertFalse(route.copy(id = null).takesNotes())
        assertFalse(route.copy(corrected = true).takesNotes())
        // Before the core has measured the line no place on it can be told.
        assertFalse(route.copy(along = emptyList()).takesNotes())
    }

    @Test
    fun aNudgeStaysOnTheRoute() {
        assertEquals(150.0, nudged(50.0, 100.0, 200.0), 0.0)
        assertEquals(200.0, nudged(150.0, 100.0, 200.0), 0.0)
        assertEquals(0.0, nudged(50.0, -100.0, 200.0), 0.0)
    }
}
