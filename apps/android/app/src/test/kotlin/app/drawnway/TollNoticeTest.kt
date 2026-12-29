package app.drawnway

import app.drawnway.car.CarCommand
import app.drawnway.car.CarView
import app.drawnway.car.carAlert
import app.drawnway.car.carMapCommands
import app.drawnway.car.carView
import app.drawnway.core.CameraAhead
import app.drawnway.core.CameraKind
import app.drawnway.core.DistanceUnit
import app.drawnway.core.DriveState
import app.drawnway.core.NextTurn
import app.drawnway.core.Point
import app.drawnway.core.ShownDistance
import app.drawnway.core.Sign
import app.drawnway.core.TollAhead
import app.drawnway.core.TollSum
import org.junit.Assert.assertEquals
import org.junit.Test

class TollNoticeTest {
    private val driving = UiState(phase = Phase.Driving)
    private val price = TollSum(amount = 12.5, currency = "BRL")
    private val tag = TollTag(price, "2026-03")

    private val fix =
        DriveState(
            position = Point(0.0, 0.0),
            bearingDeg = 0.0,
            speedKph = 80.0,
            remainingM = 9_000.0,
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
            toll = TollAhead(alongM = 2_000.0, distanceM = 500.0, price = price, asOf = "2026-03", own = false),
        )

    private val shown = ShownDistance(500.0, 0u, DistanceUnit.METERS)

    private fun rounded(
        meters: Double,
        preferences: Preferences,
    ) = ShownDistance(meters, 0u, DistanceUnit.METERS)

    @Test
    fun theSamePriceAndDateAreInTheNoticeOverOtherAppsTheWindowAndTheCar() {
        val over = roadHeadsUp(driving, fix, onScreen = false, round = ::rounded)
        assertEquals(RoadHeadsUp(RoadAlertKind.Toll, 500.0, shown, tag), over)
        assertEquals(RoadAlertKind.Toll to 500.0, windowAlert(fix))
        assertEquals(tag, fix.toll?.tag)
        assertEquals(AlertLine(R.string.notice_toll, shown, tag), carAlert(driving, fix, ::rounded))
    }

    @Test
    fun insideAZoneWithCamerasATollAheadIsToldOnEverySurface() {
        val zone = fix.copy(camera = CameraAhead(CameraKind.SPEED, distanceM = null, limitKph = null))
        assertEquals(RoadAlertKind.Toll to 500.0, windowAlert(zone))
        assertEquals(AlertLine(R.string.notice_toll, shown, tag), carAlert(driving, zone, ::rounded))
    }

    @Test
    fun theLastInstructionCanBeSaidAgainFromTheCarWhileThereIsOne() {
        val turn = NextTurn(Sign.LEFT, null, null, 300.0, then = null, tricky = null)
        val withTurn = carView(driving, fix.copy(next = turn), true, ::rounded, 0L) as CarView.Driving
        val without = carView(driving, fix, true, ::rounded, 0L)

        assertEquals(listOf(CarCommand.Repeat), carMapCommands(withTurn))
        assertEquals(emptyList<CarCommand>(), carMapCommands(without))
    }
}
