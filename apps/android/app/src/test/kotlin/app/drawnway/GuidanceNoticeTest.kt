package app.drawnway

import app.drawnway.core.DriveState
import app.drawnway.core.NextTurn
import app.drawnway.core.Point
import app.drawnway.core.Sign
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GuidanceNoticeTest {
    private val driving = UiState(phase = Phase.Driving)

    private fun fix(
        distance: Double,
        offRoute: Boolean = false,
    ) = DriveState(
        position = Point(0.0, 0.0),
        bearingDeg = 0.0,
        speedKph = 40.0,
        remainingM = 900.0,
        next = NextTurn(Sign.LEFT, null, null, distance),
        offRoute = offRoute,
        confident = true,
    )

    @Test
    fun waitingForGpsUntilTheFirstFix() {
        assertEquals(GuidanceNotice(R.string.waiting_for_gps), guidanceNotice(driving, null))
    }

    @Test
    fun aDeviationTakesPrecedenceOverTheUpcomingTurn() {
        assertEquals(GuidanceNotice(R.string.off_route), guidanceNotice(driving, fix(40.0, offRoute = true)))
    }

    @Test
    fun aFixWithoutATurnShowsTheRemainingDistance() {
        val notice = guidanceNotice(driving, fix(30.0).copy(next = null))
        assertEquals(GuidanceNotice(R.string.navigation_active, 900), notice)
    }

    @Test
    fun noNoticeOutsideAnActiveTripEvenWithAStaleFix() {
        for (phase in Phase.entries.filterNot { it == Phase.Driving }) {
            assertNull(guidanceNotice(UiState(phase), fix(30.0)))
        }
    }

    @Test
    fun onlyVisibleChangesArePublishedAndArrivalEndsCollection() =
        runTest {
            val state = MutableStateFlow(driving)
            val fixes = MutableStateFlow<DriveState?>(null)
            val notices = mutableListOf<GuidanceNotice>()
            val collector = launch { guidanceNotices(state, fixes).toList(notices) }
            testScheduler.runCurrent()
            for (distance in listOf(82.0, 81.0, 70.0)) {
                fixes.value = fix(distance)
                testScheduler.runCurrent()
            }
            state.value = driving.copy(phase = Phase.Arrived)
            collector.join()
            assertEquals(
                listOf(
                    GuidanceNotice(R.string.waiting_for_gps),
                    GuidanceNotice(R.string.sign_left, 80),
                    GuidanceNotice(R.string.sign_left, 70),
                ),
                notices,
            )
        }
}
