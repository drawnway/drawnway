package app.drawnway

import app.drawnway.core.Point
import app.drawnway.nav.RoadAnswer
import app.drawnway.nav.RoadProblem
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class WayBackAskTest {
    private var wanted = true
    private var path = emptyList<Point>()

    private fun shownAfter(answer: () -> RoadAnswer): WayBackShown {
        var shown = WayBackShown()
        runTest {
            val core = WayBackCore(request = { "{}".takeIf { wanted } }, take = { path })
            val wayBack = WayBack(this, StandardTestDispatcher(testScheduler), core) { answer() }
            wayBack.ask()
            testScheduler.advanceUntilIdle()
            shown = wayBack.shown.value
        }
        return shown
    }

    @Test
    fun aFailureIsToldOnlyWhileTheDriverStillWaitsForAPath() {
        val offline = RoadAnswer(problem = RoadProblem.Unreachable)
        assertEquals(WayBackShown(problem = WayBackProblem.NoConnection), shownAfter { offline })
        val late =
            shownAfter {
                wanted = false
                offline
            }
        assertEquals(WayBackShown(), late)
    }

    @Test
    fun anAnswerTheCoreCannotUseIsNoWay() {
        assertEquals(WayBackShown(problem = WayBackProblem.NoWay), shownAfter { RoadAnswer(bytes = byteArrayOf()) })
        path = listOf(Point(1.0, 1.0), Point(1.0, 2.0))
        assertEquals(WayBackShown(path = path), shownAfter { RoadAnswer(bytes = byteArrayOf()) })
    }
}
