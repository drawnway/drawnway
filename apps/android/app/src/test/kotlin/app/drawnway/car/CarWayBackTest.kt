package app.drawnway.car

import app.drawnway.R
import app.drawnway.WayBackProblem
import app.drawnway.WayBackShown
import app.drawnway.core.Point
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class CarWayBackTest {
    /** What the car says at a tap that is answered with [answer]. */
    private fun saidFor(
        answer: WayBackShown,
        toCharger: Boolean = false,
    ): List<Int> {
        val said = mutableListOf<Int>()
        runTest {
            // What an earlier tap ended with is not said again.
            val shown = MutableStateFlow(WayBackShown(problem = WayBackProblem.NoWay))
            launch { askWayBack({ shown.value = WayBackShown(asking = true) }, shown, toCharger) { said += it } }
            testScheduler.runCurrent()
            assertEquals(listOf(R.string.road_finding), said)
            shown.value = answer
        }
        return said
    }

    @Test
    fun aWayToAChargerThatIsNotFoundIsNamedForTheCharger() {
        assertEquals(R.string.ev_way_none, saidFor(WayBackShown(problem = WayBackProblem.NoWay), toCharger = true).last())
    }

    @Test
    fun aTapThatDrawsNothingSaysWhy() {
        assertEquals(R.string.way_back_offline, saidFor(WayBackShown(problem = WayBackProblem.NoConnection)).last())
        assertEquals(R.string.way_back_none, saidFor(WayBackShown(problem = WayBackProblem.NoWay)).last())
    }

    @Test
    fun aWayThatCameIsShownByTheMapAlone() {
        val way = WayBackShown(path = listOf(Point(1.0, 1.0), Point(1.0, 2.0)))
        assertEquals(listOf(R.string.road_finding), saidFor(way))
    }
}
