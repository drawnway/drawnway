package app.drawnway

import app.drawnway.core.CoreEvent
import app.drawnway.core.Point
import app.drawnway.core.RouteFileProblem
import app.drawnway.core.TripTotals
import app.drawnway.core.Update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class UiStateTest {
    private val route = LoadedRoute(name = "Loop", lengthMeters = 1_200.0, turns = 3, line = emptyList())

    private fun totals(wayDriven: Boolean) =
        TripTotals(
            distanceM = 1_000.0,
            durationS = 120.0,
            averageKph = 30.0,
            topKph = 40.0,
            overLimitS = 0.0,
            arrived = true,
            arrivedAt = null,
            wayDriven = wayDriven,
        )

    private fun update(vararg events: CoreEvent) =
        Update(events = events.toList(), effects = emptyList(), drive = null, wakeAtMs = null, paused = false, signalWeak = false)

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
    fun `what a calculated route could not keep off is told again once it is open`() {
        val plan = RoadPlan(notice = Problem.LowEmissionInside)
        val after = UiState(phase = Phase.Loading, plan = plan).afterRouteLoad(RouteLoad.Loaded(route))
        assertEquals(Problem.LowEmissionInside, after.problem)
    }

    @Test
    fun aRouteCalculatedAgainTellsItsOwnNoticeAndNotTheOneBefore() {
        val before = UiState(plan = RoadPlan(notice = Problem.NearestOpenRoad), problem = Problem.NearestOpenRoad)

        assertNull(before.noticing(null).problem)
        assertEquals(Problem.LowEmissionNoWay, before.noticing(Problem.LowEmissionNoWay).problem)
        assertEquals(Problem.NoGps, before.copy(problem = Problem.NoGps).noticing(null).problem)
    }

    @Test
    fun aRouteThatCouldNotBeSavedIsReadyAndSaysSo() {
        val after = UiState(phase = Phase.Loading).afterRouteLoad(RouteLoad.Loaded(route, kept = false))
        assertEquals(Phase.Ready, after.phase)
        assertEquals(Problem.RouteNotKept, after.problem)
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

    @Test
    fun aSecondLoadOrALoadOverATripIsRefused() {
        assertEquals(Phase.Loading, UiState(problem = Problem.BadFile).loading()?.phase)
        assertNull(UiState(problem = Problem.BadFile).loading()?.problem)
        assertNull(UiState(phase = Phase.Loading).loading())
        assertNull(UiState(phase = Phase.Driving).loading())
    }

    @Test
    fun aSavedRouteOpensUnderTheNameItHasInTheLibrary() {
        val route = LoadedRoute(name = "In the file", lengthMeters = 10.0, turns = 0, line = emptyList())
        val entry = SavedRoute("id", "Renamed", 10.0, 0, 1)
        assertEquals("Renamed", route.named(entry).name)
        assertEquals("In the file", route.named(entry.copy(name = null)).name)
        assertEquals("In the file", route.named(null).name)
    }

    @Test
    fun onlyARouteAtRestCanBePutAway() {
        val route = LoadedRoute(name = null, lengthMeters = 10.0, turns = 0, line = emptyList())
        for (phase in listOf(Phase.Ready, Phase.Arrived)) {
            val after = UiState(phase = phase, route = route, problem = Problem.Other).withoutRoute()
            assertEquals(UiState(), after)
        }
        val driving = UiState(phase = Phase.Driving, route = route)
        assertEquals(driving, driving.withoutRoute())
    }

    @Test
    fun aWeakSignalIsNotCalledNoSignal() {
        val driving = UiState(phase = Phase.Driving, route = route)
        assertNull(driving.signalTitle())
        val weak = driving.afterUpdate(update(CoreEvent.SIGNAL_LOST).copy(signalWeak = true))
        assertEquals(R.string.signal_weak_title, weak.signalTitle())
        assertEquals(R.string.signal_lost_title, weak.afterUpdate(update()).signalTitle())
        assertNull(weak.afterUpdate(update(CoreEvent.SIGNAL_BACK)).signalTitle())
    }

    @Test
    fun losingTheSignalIsShownUntilItIsBackOrTheTripEnds() {
        val driving = UiState(phase = Phase.Driving, route = route)
        val lost = driving.afterUpdate(update(CoreEvent.SIGNAL_LOST))
        assertEquals(true, lost.signalLost)
        assertEquals(false, lost.afterUpdate(update(CoreEvent.SIGNAL_BACK)).signalLost)
        assertEquals(false, lost.afterUpdate(update(CoreEvent.ARRIVED)).signalLost)
    }

    @Test
    fun aTripIsOfferedAgainOnlyWhileItsRouteIsKeptAndItIsRecent() {
        val saved = SavedRoute(id = "a", name = "Loop", lengthMeters = 1.0, turns = 0, addedAtMillis = 0)
        val marker = TripMarker(routeId = "a", reversed = false, startedAtMillis = 1_000)
        assertEquals(saved, UiState(saved = listOf(saved), resumable = marker).resumableRoute())
        assertNull(UiState(saved = emptyList(), resumable = marker).resumableRoute())
        assertEquals(true, marker.freshAt(1_000 + 60 * 60 * 1000L))
        assertEquals(false, marker.freshAt(1_000 + 13 * 60 * 60 * 1000L))
        // A clock that went backwards says nothing about the trip.
        assertEquals(false, marker.freshAt(0))
    }

    @Test
    fun theLanguageOfTheSystemSettingIsOneTheAppShipsOrTheDevices() {
        assertNull(appLanguageOf(""))
        assertEquals(AppLanguage.PortugueseBrazil, appLanguageOf("pt-BR"))
        assertEquals(AppLanguage.PortugueseBrazil, appLanguageOf("pt-PT,en"))
        assertEquals(AppLanguage.ChineseSimplified, appLanguageOf("zh-Hans-CN"))
        assertNull(appLanguageOf("fr-FR"))
    }

    @Test
    fun aPausedTripSaysSoUntilItGoesOnOrEnds() {
        val driving = UiState(phase = Phase.Driving)
        val paused = driving.afterUpdate(update().copy(paused = true))
        assertTrue(paused.paused)
        assertSame(paused, paused.afterUpdate(update().copy(paused = true)))
        assertFalse(paused.afterUpdate(update()).paused)
        assertFalse(paused.afterUpdate(update(CoreEvent.ARRIVED).copy(paused = true)).paused)
    }

    @Test
    fun theKeyOfATripMatchesOnlyItsRouteAndDirection() {
        val marker = TripMarker("a1", reversed = true, startedAtMillis = 0)
        assertEquals(marker.resumeKey(), route.copy(id = "a1", reversed = true).resumeKey())
        // The same route the other way, another route, and a file that is not in the library.
        assertFalse(marker.resumeKey() == route.copy(id = "a1", reversed = false).resumeKey())
        assertFalse(marker.resumeKey() == route.copy(id = "b2", reversed = true).resumeKey())
        assertNull(route.copy(id = null).resumeKey())
    }

    @Test
    fun aSuggestedBreakStaysOnScreenUntilTheDriverPausesOrArrives() {
        val driving = UiState(phase = Phase.Driving, route = route)
        val due = driving.afterUpdate(update(CoreEvent.BREAK_SUGGESTED))
        assertTrue(due.breakDue)
        // It outlasts the positions that follow.
        assertTrue(due.afterUpdate(update()).breakDue)
        assertFalse(due.afterUpdate(update().copy(paused = true)).breakDue)
        assertFalse(due.afterUpdate(update(CoreEvent.ARRIVED)).breakDue)
        // A stop long enough with the trip left on was the break, and the core says so.
        assertFalse(due.afterUpdate(update(CoreEvent.BREAK_TAKEN)).breakDue)
    }

    @Test
    fun aBreakThatFallsDueAsTheSignalComesBackIsNotLost() {
        val blind = UiState(phase = Phase.Driving, route = route, signalLost = true)
        val both = blind.afterUpdate(update(CoreEvent.SIGNAL_BACK, CoreEvent.BREAK_SUGGESTED))
        assertFalse(both.signalLost)
        assertTrue(both.breakDue)
        // An arrival in the same answer still ends the trip with neither note.
        val arrived = blind.afterUpdate(update(CoreEvent.SIGNAL_BACK, CoreEvent.BREAK_SUGGESTED, CoreEvent.ARRIVED))
        assertEquals(Phase.Arrived, arrived.phase)
        assertFalse(arrived.breakDue)
    }

    @Test
    fun onlyAWayDrivenStraightToAPlaceIsOfferedToBeKept() {
        // The core says whether the trip left a way: none on a route, none when part of it was not seen.
        val driving = UiState(phase = Phase.Driving, route = route.copy(toPlace = Point(48.0, 2.0)))
        assertEquals(DrivenWay.None, driving.afterUpdate(update(CoreEvent.ARRIVED), null).driven)
        assertEquals(DrivenWay.None, driving.afterUpdate(update(CoreEvent.ARRIVED), totals(wayDriven = false)).driven)
        val arrived = driving.afterUpdate(update(CoreEvent.ARRIVED), totals(wayDriven = true))
        assertEquals(DrivenWay.Offered, arrived.driven)

        // An answer nobody waits for changes nothing.
        assertSame(arrived, arrived.keptDriven(true))
        val keeping = arrived.copy(driven = DrivenWay.Keeping)
        assertEquals(DrivenWay.Kept, keeping.keptDriven(true).driven)
        // One that failed says so and can be asked for again.
        val failed = keeping.keptDriven(false)
        assertEquals(DrivenWay.Offered, failed.driven)
        assertEquals(Problem.Other, failed.problem)
        // Asked again, the failure before it is not shown beside what the new try comes to.
        val again = failed.keepingDriven()
        assertEquals(DrivenWay.Keeping, again.driven)
        assertNull(again.problem)
        assertNull(again.keptDriven(true).problem)
        // With no way to give after all, the offer goes: asking again would fail the same.
        assertEquals(DrivenWay.None, keeping.keptDriven(null).driven)
    }
}
