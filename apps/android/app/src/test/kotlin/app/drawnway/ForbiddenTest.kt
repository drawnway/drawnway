package app.drawnway

import app.drawnway.core.Forbidden
import app.drawnway.core.Point
import app.drawnway.core.ProblemKind
import app.drawnway.core.RouteCheck
import app.drawnway.core.RouteProblem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForbiddenTest {
    private val line = listOf(Point(0.0, 0.0), Point(0.0, 0.1))
    private val route = LoadedRoute(name = "Test", lengthMeters = 900.0, turns = 2, line = line, id = "a")
    private val noRoad = problem(ProblemKind.NO_ROAD, 100.0)
    private val wrongWay = problem(ProblemKind.WRONG_WAY, 400.0)

    private fun problem(
        kind: ProblemKind,
        fromM: Double,
    ) = RouteProblem(kind, fromM, fromM + 50.0, Point(0.0, 0.05), null, line)

    private fun found(
        vararg problems: RouteProblem,
        asks: Boolean = true,
    ): UiState {
        val check = RouteCheck(problems.toList(), 900.0, 900.0, true)
        return UiState(
            route = route,
            phase = Phase.Ready,
            preferences = Preferences(askToRecalculate = asks),
            routeCheck = RouteCheckState(route = route, check = check),
        )
    }

    private fun UiState.with(
        status: VersionStatus,
        left: List<RouteProblem> = emptyList(),
    ) = copy(versions = RouteVersions("a", false, refusedNow(), status, asked = listOf(wrongWay), left = left))

    @Test
    fun aWrongWayIsAskedAboutEvenWithTheSwitchOffOrAnsweredBefore() {
        assertEquals(listOf(wrongWay), found(noRoad, wrongWay, asks = false).question())

        val asked = found(noRoad, wrongWay)
        assertEquals(listOf(noRoad, wrongWay), asked.question())
        val kept = KeptAsDrawn.adding(null, answerMark(route, emptyList()), listOf(noRoad, wrongWay))
        assertEquals(listOf(wrongWay), asked.copy(routeCheck = asked.routeCheck.copy(asDrawn = kept)).question())
    }

    @Test
    fun aStreetClosedAtThisHourHoldsTheTripBackAsAWrongWayDoes() {
        val closed = problem(ProblemKind.CLOSED_NOW, 400.0)
        val state = found(closed, asks = false)
        assertEquals(listOf(closed), state.question())
        assertEquals(setOf(closed), listOf(closed).toBeRecalculated())
        assertEquals(Forbidden.FIRST, state.forbidden())
    }

    @Test
    fun aCalculatedRouteAlongAStreetClosedNowWaitsForItsWayAround() {
        val drawn = found(problem(ProblemKind.CLOSED_NOW, 400.0))
        val calculated = route.copy(calculated = true)
        val state = drawn.copy(route = calculated, routeCheck = drawn.routeCheck.copy(route = calculated))
        assertEquals(Forbidden.FIRST, state.forbidden())
        assertEquals(Forbidden.FIRST, state.with(VersionStatus.Asking).forbidden())
        assertEquals(Forbidden.UNSOLVED, state.with(VersionStatus.Failed).forbidden())
        // Its other stretches follow the map's own roads.
        val other = found(wrongWay)
        assertEquals(Forbidden.NONE, other.copy(route = calculated, routeCheck = other.routeCheck.copy(route = calculated)).forbidden())
    }

    @Test
    fun noTipTakesTheRoomOfAQuestion() {
        assertNull(found(noRoad).hint())
        assertNull(found(wrongWay).with(VersionStatus.Asking).hint())
        assertEquals(Hint.Details, found().hint())
    }

    @Test
    fun whatHasNoRoadRightBesideAForbiddenStretchGoesWithIt() {
        val before = problem(ProblemKind.NO_ROAD, 340.0)
        val after = problem(ProblemKind.NO_ROAD, 460.0)
        val further = problem(ProblemKind.NO_ROAD, 520.0)
        val far = problem(ProblemKind.NO_ROAD, 800.0)
        val street = problem(ProblemKind.REFUSED_STREET, 455.0)
        val all = listOf(before, wrongWay, street, after, further, far)
        assertEquals(setOf(before, wrongWay, after, further), all.toBeRecalculated())
        assertTrue(listOf(before, after, street).toBeRecalculated().isEmpty())
    }

    @Test
    fun theTripWaitsForAnotherWayBeingAskedFor() {
        assertTrue(UiState().mayStart())
        assertFalse(UiState(findingRoad = true).mayStart())
        assertFalse(found(wrongWay).mayStart())
    }

    @Test
    fun theTripWaitsWhileAWayAroundMayBeHad() {
        val state = found(wrongWay)
        assertEquals(Forbidden.FIRST, state.forbidden())
        assertEquals(Forbidden.FIRST, state.with(VersionStatus.Asking).forbidden())
        // Corrected, but the line as drawn was chosen again.
        assertEquals(Forbidden.CHOOSE, state.with(VersionStatus.Ready).forbidden())
        val corrected = state.with(VersionStatus.Ready).copy(route = route.copy(corrected = true))
        assertEquals(Forbidden.NONE, corrected.forbidden())
    }

    @Test
    fun withNoWayAroundTheDriverIsToldAndMayGo() {
        val state = found(wrongWay)
        assertEquals(Forbidden.REMAINS, state.with(VersionStatus.NoneFound).forbidden())
        // Not the same as no way: it was never found out.
        assertEquals(Forbidden.UNSOLVED, state.with(VersionStatus.Failed).forbidden())
        assertEquals(Forbidden.UNSOLVED, state.with(VersionStatus.TooMany).forbidden())
        val partly = state.with(VersionStatus.Ready, left = listOf(wrongWay)).copy(route = route.copy(corrected = true))
        assertEquals(Forbidden.REMAINS, partly.forbidden())
    }

    @Test
    fun aCorrectedLineReadBackAfterARestartStillTellsOfWhatRemains() {
        val fixed = route.copy(corrected = true)
        val state = found(wrongWay)
        val opened = state.copy(route = fixed, routeCheck = state.routeCheck.copy(route = fixed))
        assertEquals(Forbidden.REMAINS, opened.forbidden())
        val recalled = RouteVersions("a", false, state.refusedNow(), VersionStatus.Ready, asked = emptyList())
        assertEquals(Forbidden.REMAINS, opened.copy(versions = recalled).forbidden())
    }

    @Test
    fun whatIsTheDriversToDecideHoldsNoTripBack() {
        assertEquals(Forbidden.NONE, found(noRoad, problem(ProblemKind.REFUSED_STREET, 300.0)).forbidden())
        assertTrue(found(noRoad, asks = false).question().isEmpty())
    }
}
