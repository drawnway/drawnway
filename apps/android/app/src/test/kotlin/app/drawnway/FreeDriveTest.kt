package app.drawnway

import app.drawnway.core.DistanceUnit
import app.drawnway.core.DriveState
import app.drawnway.core.Point
import app.drawnway.core.ShownDistance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FreeDriveTest {
    private val free = UiState(phase = Phase.Driving, freeDrive = true)

    @Test
    fun aFreeDriveStartsWithNoRouteOpenAndATripOnlyWithOne() {
        assertEquals(listOf(Phase.Idle), Phase.entries.filter { it.canStart(free = true) })
        assertEquals(listOf(Phase.Ready), Phase.entries.filter { it.canStart(free = false) })
    }

    @Test
    fun stoppingADriveWithNoRouteGoesBackToTheStart() {
        val stopped = free.copy(paused = true, signalLost = true).stopped()

        assertEquals(UiState(phase = Phase.Idle), stopped)
    }

    @Test
    fun stoppingATripOnARouteGoesBackToTheRoute() {
        assertEquals(Phase.Ready, UiState(phase = Phase.Driving).stopped().phase)
    }

    @Test
    fun theWayDrivenIsOfferedOnlyWhileNothingElseHasStarted() {
        assertEquals(DrivenWay.Offered, UiState().offeringDriven(true).driven)
        assertEquals(DrivenWay.None, UiState().offeringDriven(false).driven)
        assertEquals(DrivenWay.None, free.offeringDriven(true).driven)
    }

    @Test
    fun theNotificationOfADriveWithNoRouteTellsNoDistanceLeftNorArrival() {
        val fix =
            DriveState(
                position = Point(0.0, 0.0),
                bearingDeg = 0.0,
                speedKph = 40.0,
                remainingM = 0.0,
                timeLeftS = null,
                next = null,
                turnTowardDeg = null,
                speeding = false,
                camera = null,
                zone = null,
                ahead = null,
                offRoute = false,
                offRouteByM = null,
                confident = true,
            )

        val notice = guidanceNotice(free, fix, { meters, _ -> ShownDistance(meters, 0u, DistanceUnit.METERS) }, 0L)

        assertEquals(R.string.navigation_active, notice?.title)
        assertNull(notice?.left)
        assertNull(notice?.arrival)
        assertNull(notice?.progress)
    }
}
