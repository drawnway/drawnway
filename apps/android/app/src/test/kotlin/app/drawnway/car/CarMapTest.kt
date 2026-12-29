package app.drawnway.car

import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import app.drawnway.LoadedRoute
import app.drawnway.Phase
import app.drawnway.PlacePin
import app.drawnway.Problem
import app.drawnway.UiState
import app.drawnway.core.Point
import app.drawnway.lookingAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarMapTest {
    private val screen = IntSize(1_000, 600)
    private val end = Point(-23.5874, -46.6576)
    private val line = listOf(Point(-23.5614, -46.6559), end)

    @Test
    fun nothingIsCoveredUntilTheHostSaysWhatIsSeen() {
        assertEquals(CoveredEdges(0, 0, 0), coveredEdges(screen, IntRect.Zero, fromRight = false))
    }

    @Test
    fun eachEdgeIsCoveredByWhatIsLeftOutOfThePartSeen() {
        val seen = IntRect(400, 80, 950, 510)

        assertEquals(CoveredEdges(start = 400, end = 50, bottom = 90), coveredEdges(screen, seen, fromRight = false))
        assertEquals(CoveredEdges(start = 50, end = 400, bottom = 90), coveredEdges(screen, seen, fromRight = true))
    }

    @Test
    fun aPartSeenLargerThanTheSurfaceCoversNothing() {
        assertEquals(CoveredEdges(0, 0, 0), coveredEdges(screen, IntRect(-10, -10, 1_100, 700), fromRight = false))
    }

    @Test
    fun aPlaceChosenStaysInViewWhenNoRoadIsFoundToIt() {
        val asked = UiState(problem = Problem.NoLocation).lookingAt(PlacePin(end))
        val failed = asked.copy(problem = Problem.NoRoad)

        assertNull(asked.problem)
        assertEquals(end, carTarget(failed).focus)
        assertEquals(false, carTarget(failed).atRest)
        // A trip under way keeps the map.
        val driving = UiState(phase = Phase.Driving)
        assertEquals(driving, driving.lookingAt(PlacePin(end)))
    }

    @Test
    fun aPlaceWithNoRouteToItIsLookedAt() {
        val route = LoadedRoute(name = "Test", lengthMeters = 900.0, turns = 1, line = emptyList(), id = "a", toPlace = end)

        assertEquals(end, carTarget(UiState(route = route)).focus)
        // With a line the whole of it is framed, and on a trip the vehicle is followed.
        assertNull(carTarget(UiState(phase = Phase.Ready, route = route.copy(line = line))).focus)
        assertNull(carTarget(UiState(phase = Phase.Driving, route = route)).focus)
    }
}
