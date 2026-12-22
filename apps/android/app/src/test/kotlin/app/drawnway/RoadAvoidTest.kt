package app.drawnway

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** About 111 m east of the start for each thousandth of a degree, at the equator. */
private val EAST_LINE = listOf(Point(0.0, 0.0), Point(0.0, 0.01))

private fun calculated(avoided: List<Point> = emptyList()) =
    UiState(
        phase = Phase.Ready,
        route = LoadedRoute("road", 1_000.0, 0, EAST_LINE, calculated = true),
        plan = RoadPlan(destination = PlacePin(EAST_LINE.last(), "end"), avoided = avoided),
    )

class RoadAvoidTest {
    private val spots = List(MAX_AVOIDED) { Point(0.0, it.toDouble()) }

    @Test
    fun spotsAreLimitedAndNotTakenTwice() {
        assertNull(withAvoided(spots, Point(1.0, 1.0)))
        assertNull(withAvoided(spots.take(1), spots[0]))
        assertEquals(MAX_AVOIDED, withAvoided(spots.drop(1), Point(1.0, 1.0))?.size)
    }

    @Test
    fun aSpotIsRemovedByItsPlace() {
        assertEquals(listOf(spots[0], spots[2]), withoutAvoided(spots.take(3), 1))
        assertNull(withoutAvoided(spots, MAX_AVOIDED))
    }

    @Test
    fun aPressNearTheLineIsBroughtOntoIt() {
        val onRoute = nearestOnLine(EAST_LINE, Point(0.0002, 0.005))

        assertEquals(0.0, onRoute?.lat ?: Double.NaN, 1e-9)
        assertEquals(0.005, onRoute?.lng ?: Double.NaN, 1e-9)
    }

    @Test
    fun aPressAwayFromTheLineIsNotOnIt() {
        assertNull(nearestOnLine(EAST_LINE, Point(0.0005, 0.005)))
        assertNull(nearestOnLine(EAST_LINE, Point(0.0, 0.0105)))
        assertNull(nearestOnLine(emptyList(), Point(0.0, 0.0)))
    }

    @Test
    fun theLineIsFoundAcrossTheDateLine() {
        val across = listOf(Point(0.0, 179.999), Point(0.0, -179.999))

        assertTrue(nearestOnLine(across, Point(0.0001, -179.9995)) != null)
    }

    @Test
    fun onlyACalculatedRouteNotYetStartedTakesSpots() {
        val state = calculated()

        assertTrue(state.canAvoid())
        assertFalse(state.copy(route = state.route?.copy(calculated = false)).canAvoid())
        assertFalse(state.copy(phase = Phase.Driving).canAvoid())
        assertFalse(calculated(spots).canAvoid())
        assertEquals(spots, calculated(spots).avoidedOnMap())
    }
}
