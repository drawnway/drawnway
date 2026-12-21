package app.drawnway

import app.drawnway.core.CoreEvent
import app.drawnway.core.RouteFileProblem
import app.drawnway.core.Update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class UiStateTest {
    private val route = LoadedRoute(name = "Loop", lengthMeters = 1_200.0, turns = 3, line = emptyList())

    private fun update(vararg events: CoreEvent) = Update(events = events.toList(), effects = emptyList(), drive = null)

    @Test
    fun arrivingEndsATripThatWasDriving() {
        val driving = UiState(phase = Phase.Driving, route = route)
        assertEquals(Phase.Arrived, driving.afterUpdate(update(CoreEvent.ARRIVED)).phase)
    }

    @Test
    fun anUpdateWithoutArrivalKeepsDriving() {
        val driving = UiState(phase = Phase.Driving, route = route)
        assertSame(driving, driving.afterUpdate(update()))
    }

    @Test
    fun anUpdateAfterTheDriverStoppedChangesNothing() {
        val stopped = UiState(phase = Phase.Ready, route = route)
        assertSame(stopped, stopped.afterUpdate(update(CoreEvent.ARRIVED)))
    }

    @Test
    fun aLoadedRouteIsReadyAndClearsTheProblem() {
        val before = UiState(phase = Phase.Loading, problem = Problem.BadFile)
        val after = before.afterRouteLoad(RouteLoad.Loaded(route))
        assertEquals(Phase.Ready, after.phase)
        assertEquals(route, after.route)
        assertNull(after.problem)
    }

    @Test
    fun aBadFileWithNoRouteGoesBackToIdle() {
        val after = UiState(phase = Phase.Loading).afterRouteLoad(RouteLoad.BadFile())
        assertEquals(Phase.Idle, after.phase)
        assertEquals(Problem.BadFile, after.problem)
    }

    @Test
    fun aBadFileKeepsTheRouteThatWasLoaded() {
        val after = UiState(phase = Phase.Loading, route = route).afterRouteLoad(RouteLoad.BadFile())
        assertEquals(Phase.Ready, after.phase)
        assertEquals(route, after.route)
    }

    @Test
    fun aMissingCoreIsAGenericProblemNotABadFile() {
        val after = UiState(phase = Phase.Loading).afterRouteLoad(RouteLoad.Unavailable)
        assertEquals(Problem.Other, after.problem)
        assertEquals(Phase.Idle, after.phase)
    }

    @Test
    fun everyFileProblemOfTheCoreHasItsOwnMessageOrTheGenericOne() {
        assertEquals(Problem.FileTooLarge, fileProblem(RouteFileProblem.TOO_LARGE))
        assertEquals(Problem.FileCompressed, fileProblem(RouteFileProblem.COMPRESSED))
        assertEquals(Problem.FileWithoutLine, fileProblem(RouteFileProblem.NO_LINE))
        assertEquals(Problem.FileBadPoint, fileProblem(RouteFileProblem.BAD_POINT))
        assertEquals(Problem.FileTooLong, fileProblem(RouteFileProblem.TOO_LONG))
        for (generic in listOf(RouteFileProblem.NOT_ROUTE_FILE, RouteFileProblem.UNUSABLE, null)) {
            assertEquals(Problem.BadFile, fileProblem(generic))
        }
    }

    @Test
    fun aBadFileCarriesTheProblemTheCoreNamed() {
        val after = UiState(phase = Phase.Loading).afterRouteLoad(RouteLoad.BadFile(Problem.FileCompressed))
        assertEquals(Problem.FileCompressed, after.problem)
    }
}
