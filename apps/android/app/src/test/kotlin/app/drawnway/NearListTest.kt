package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Public places of Paris and Lyon.
private val LINE = listOf(Point(48.8606, 2.3376), Point(48.8656, 2.3212))

class NearListTest {
    private val near = spot(1u, Point(48.8620, 2.3300))
    private val far = spot(2u, Point(45.7600, 4.8300))

    @Test
    fun aChangeFarFromTheRouteIsNoChange() {
        assertTrue(listOf(near).isSameListAs(listOf(near, far), LINE))
        assertTrue(listOf(near, far).isSameListAs(listOf(near), LINE))
        assertTrue(isListOf(listMark(listOf(near), LINE), listOf(near, far), LINE))
        assertTrue(isListOf(listMark(listOf(near, far), LINE), listOf(near), LINE))

        val route = LoadedRoute(name = "Test", lengthMeters = 900.0, turns = 2, line = LINE, id = "a")
        assertEquals(answerMark(route, listOf(near)), answerMark(route, listOf(near, far)))
    }

    @Test
    fun aChangeNearTheRouteIsOne() {
        val moved = spot(1u, Point(48.8630, 2.3280))
        for (other in listOf(emptyList(), listOf(moved), listOf(near.copy(enabled = false)))) {
            assertFalse(listOf(near).isSameListAs(other, LINE))
            assertFalse(isListOf(listMark(listOf(near), LINE), other, LINE))
            assertFalse(isListOf(listMark(other, LINE), listOf(near), LINE))
        }
    }

    @Test
    fun anAreaAroundTheRouteIsNearThoughItsCornersAreFar() {
        val corners = listOf(Point(48.0, 1.5), Point(48.0, 3.2), Point(49.7, 3.2), Point(49.7, 1.5))
        val area = RefusedEntry(3u, "Around", enabled = true, place = RefusedPlace.Area(corners))

        assertEquals(listOf(area), listOf(area, far).near(LINE))
    }

    private fun spot(
        id: UInt,
        at: Point,
    ) = RefusedEntry(id, "Place", enabled = true, place = RefusedPlace.Spot(at))
}
