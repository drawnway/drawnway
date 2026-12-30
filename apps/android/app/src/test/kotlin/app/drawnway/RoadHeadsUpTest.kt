package app.drawnway

import app.drawnway.core.CameraAhead
import app.drawnway.core.CameraKind
import app.drawnway.core.DistanceUnit
import app.drawnway.core.DriveState
import app.drawnway.core.HazardAhead
import app.drawnway.core.HazardKind
import app.drawnway.core.NextTurn
import app.drawnway.core.OwnAlertAhead
import app.drawnway.core.OwnAlertKind
import app.drawnway.core.Point
import app.drawnway.core.ShownDistance
import app.drawnway.core.Sign
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RoadHeadsUpTest {
    private val driving = UiState(phase = Phase.Driving)
    private val bump = HazardAhead(HazardKind.SPEED_BUMP, distanceM = 121.0, lengthM = null)

    private val fix =
        DriveState(
            position = Point(0.0, 0.0),
            bearingDeg = 0.0,
            speedKph = 40.0,
            remainingM = 900.0,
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

    private fun tens(meters: Double) = ShownDistance(Math.round(meters / 10) * 10.0, 0u, DistanceUnit.METERS)

    private fun alert(
        drive: DriveState?,
        state: UiState = driving,
        onScreen: Boolean = false,
    ) = roadHeadsUp(state, drive, onScreen) { meters, _ -> tens(meters) }

    private fun headsUp(
        meters: Double,
        kind: RoadAlertKind = RoadAlertKind.Camera,
    ) = RoadHeadsUp(kind, meters, tens(meters))

    @Test
    fun nothingDropsWhileTheAppIsSeenTheSwitchIsOffOrNoTripIsUnderWay() {
        val near = fix.copy(hazard = bump)
        assertEquals(headsUp(121.0, RoadAlertKind.Bump), alert(near))
        assertNull(alert(near, onScreen = true))
        assertNull(alert(near, driving.copy(preferences = Preferences(roadAlertPopups = false))))
        assertNull(alert(near, driving.copy(paused = true)))
        assertNull(alert(near, driving.copy(signalLost = true)))
        assertNull(alert(near, UiState(phase = Phase.Ready)))
        assertNull(alert(null))
    }

    @Test
    fun aMarkOfTheDriverIsToldOutsideTheAppAndInTheFloatingWindowToo() {
        val own = OwnAlertAhead(id = 1uL, kind = OwnAlertKind.BUMP, distanceM = 80.0)
        val near = fix.copy(hazard = bump.copy(kind = HazardKind.UNPAVED), own = own)
        assertEquals(headsUp(80.0, RoadAlertKind.Bump).copy(mark = 1uL), alert(near))
        assertEquals(RoadAlertKind.Bump to 80.0, windowAlert(near))
        val camera = own.copy(kind = OwnAlertKind.CAMERA)
        assertEquals(headsUp(80.0, RoadAlertKind.Camera).copy(mark = 1uL), alert(fix.copy(own = camera)))
        val hole = own.copy(kind = OwnAlertKind.HOLE)
        assertEquals(headsUp(80.0, RoadAlertKind.Hole).copy(mark = 1uL), alert(fix.copy(own = hole)))
    }

    @Test
    fun oneAlertAtATimeAndTheNearestWins() {
        val camera = CameraAhead(CameraKind.SPEED, distanceM = 301.0, limitKph = null)
        assertEquals(headsUp(121.0, RoadAlertKind.Bump), alert(fix.copy(camera = camera, hazard = bump)))
        assertEquals(headsUp(60.0), alert(fix.copy(camera = camera.copy(distanceM = 60.0), hazard = bump)))
        val redLight = camera.copy(kind = CameraKind.RED_LIGHT)
        assertEquals(headsUp(301.0, RoadAlertKind.RedLight), alert(fix.copy(camera = redLight)))
        val zone = camera.copy(distanceM = null)
        assertEquals(headsUp(121.0, RoadAlertKind.Bump), alert(fix.copy(camera = zone, hazard = bump)))
        assertNull(alert(fix.copy(camera = zone)))
    }

    @Test
    fun theFloatingWindowWarnsUnlessATurnComesFirstOrTheRouteWasLeft() {
        val near = fix.copy(hazard = bump)
        val turn = NextTurn(Sign.LEFT, null, null, distanceM = 120.0, then = null, tricky = null)
        assertEquals(RoadAlertKind.Bump to 121.0, windowAlert(near))
        assertEquals(RoadAlertKind.Bump to 121.0, windowAlert(near.copy(next = turn.copy(distanceM = 122.0))))
        assertNull(windowAlert(near.copy(next = turn)))
        assertNull(windowAlert(near.copy(offRoute = true)))
        assertNull(windowAlert(fix))
    }

    @Test
    fun theNotificationIsShownUpdatedInPlaceAndRemoved() {
        val far = headsUp(300.0)
        assertEquals(HeadsUpStep.Keep, headsUpStep(null, null, dismissed = false))
        assertEquals(HeadsUpStep.Show, headsUpStep(null, far, dismissed = false))
        assertEquals(HeadsUpStep.Keep, headsUpStep(far, headsUp(298.0), dismissed = false))
        assertEquals(HeadsUpStep.Update, headsUpStep(far, headsUp(250.0), dismissed = false))
        assertEquals(HeadsUpStep.Cancel, headsUpStep(far, null, dismissed = false))
    }

    @Test
    fun aDismissedAlertStaysAwayUntilThereIsAnother() {
        val far = headsUp(300.0)
        assertEquals(HeadsUpStep.Keep, headsUpStep(far, headsUp(250.0), dismissed = true))
        assertEquals(HeadsUpStep.Show, headsUpStep(far, headsUp(200.0, RoadAlertKind.Bump), dismissed = true))
        // The next camera, right after the one just passed.
        assertEquals(HeadsUpStep.Show, headsUpStep(headsUp(20.0), far, dismissed = true))
    }

    @Test
    fun aSecondHoleCloseBehindADismissedOneIsShown() {
        fun hole(
            id: ULong,
            meters: Double,
        ) = checkNotNull(alert(fix.copy(own = OwnAlertAhead(id = id, kind = OwnAlertKind.HOLE, distanceM = meters))))
        assertEquals(HeadsUpStep.Keep, headsUpStep(hole(1uL, 60.0), hole(1uL, 50.0), dismissed = true))
        assertEquals(HeadsUpStep.Show, headsUpStep(hole(1uL, 50.0), hole(2uL, 80.0), dismissed = true))
    }
}
