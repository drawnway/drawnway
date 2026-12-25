package app.drawnway.ui

import app.drawnway.UnitSystem
import app.drawnway.steppedAlertKph
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

class HudFormatTest {
    @Test
    fun timeLeftIsRoundedUpToTheMinute() {
        assertEquals(ShownDuration(0, 0), shownDuration(0.0))
        assertEquals(ShownDuration(0, 1), shownDuration(1.0))
        assertEquals(ShownDuration(0, 25), shownDuration(24 * 60 + 1.0))
        assertEquals(ShownDuration(1, 5), shownDuration(65 * 60.0))
        assertEquals(ShownDuration(0, 0), shownDuration(Double.NaN))
        assertEquals(ShownDuration(0, 0), shownDuration(-30.0))
    }

    @Test
    fun timeThatHasPassedIsNeverRoundedUp() {
        // Ten seconds over the chosen speed are ten seconds, not a minute.
        assertEquals(ShownElapsed(0, 0, 10), shownElapsed(10.9))
        assertEquals(ShownElapsed(0, 0, 59), shownElapsed(59.99))
        assertEquals(ShownElapsed(0, 1, 0), shownElapsed(60.0))
        assertEquals(ShownElapsed(0, 24, 1), shownElapsed(24 * 60 + 1.0))
        assertEquals(ShownElapsed(1, 5, 30), shownElapsed(65 * 60 + 30.0))
        assertEquals(ShownElapsed(0, 0, 0), shownElapsed(Double.NaN))
        assertEquals(ShownElapsed(0, 0, 0), shownElapsed(-30.0))
    }

    @Test
    fun theArrivalTimeFollowsTheClockOfTheDevice() {
        val zone = ZoneId.of("America/Sao_Paulo")
        // 2026-12-21 17:05 UTC, which is 14:05 in São Paulo, with 25 minutes left.
        val now = 1_797_872_700_000L
        val minute = arrivalMinute(now, 25 * 60.0)
        assertEquals("14:30", formatClock(minute, zone, Locale.forLanguageTag("pt-BR"), "HH:mm"))
        assertEquals("2:30 PM", formatClock(minute, zone, Locale.US, "h:mm a").replace('\u202f', ' '))
    }

    @Test
    fun anArrivalAfterTheClocksChangeIsToldOnTheNewTime() {
        // Berlin goes from 2:00 to 3:00 on 2026-03-29. At 1:30, with an hour left, it is 3:30.
        val minute = arrivalMinute(Instant.parse("2026-03-29T00:30:00Z").toEpochMilli(), 3_600.0)
        assertEquals("03:30", formatClock(minute, ZoneId.of("Europe/Berlin"), Locale.GERMANY, "HH:mm"))
    }

    @Test
    fun speedIsShownInTheUnitsOfTheDriver() {
        assertEquals(100, shownSpeed(100.4, UnitSystem.Metric))
        assertEquals(62, shownSpeed(100.0, UnitSystem.Imperial))
        assertEquals(0, shownSpeed(-3.0, UnitSystem.Metric))
        assertEquals("mph", speedUnit(UnitSystem.Imperial))
    }

    @Test
    fun theWarningSpeedMovesInRoundStepsOfTheDriversUnits() {
        assertEquals(90, steppedAlertKph(80, UnitSystem.Metric, up = true))
        assertEquals(80, steppedAlertKph(84, UnitSystem.Metric, up = false).let { steppedAlertKph(it, UnitSystem.Metric, up = true) })
        // 80 km/h is 50 mph: one step up is 55 mph.
        assertEquals(89, steppedAlertKph(80, UnitSystem.Imperial, up = true))
        assertEquals(20, steppedAlertKph(20, UnitSystem.Metric, up = false))
        assertEquals(200, steppedAlertKph(200, UnitSystem.Metric, up = true))
    }

    @Test
    fun theCameraSitsCloseInTownAndHigherOnAFastRoad() {
        assertEquals(FollowView(zoom = 17.5, tilt = 50.0), followView(0.0, flat = false))
        assertEquals(FollowView(zoom = 16.5, tilt = 55.0), followView(65.0, flat = false))
        assertEquals(FollowView(zoom = 15.5, tilt = 60.0), followView(180.0, flat = false))
        assertEquals(FollowView(zoom = 15.5, tilt = 0.0), followView(120.0, flat = true))
        assertEquals(FollowView(zoom = 17.5, tilt = 50.0), followView(Double.NaN, flat = false))
        // The driver's choice moves the camera in or out, at every speed.
        assertEquals(FollowView(zoom = 18.5, tilt = 50.0), followView(0.0, flat = false, closer = 1.0))
        assertEquals(FollowView(zoom = 14.5, tilt = 60.0), followView(180.0, flat = false, closer = -1.0))
    }

    @Test
    fun theMapGlidesForAsLongAsTheFixesAreApartButNotAcrossAGap() {
        assertEquals(1_000, glideMillis(1_000))
        assertEquals(300, glideMillis(40))
        assertEquals(2_000, glideMillis(90_000))
        assertEquals(20, frameCap(saving = true))
        assertEquals(20, frameCap(saving = true, following = true))
        assertEquals(60, frameCap(saving = false))
    }

    @Test
    fun theBarFillsWithTheRouteDrivenAndNeverLeavesItsEnds() {
        assertEquals(0.25f, tripShare(1_000.0, 750.0), 0.001f)
        assertEquals(0f, tripShare(1_000.0, 1_200.0), 0f)
        assertEquals(1f, tripShare(1_000.0, -5.0), 0f)
        assertEquals(0f, tripShare(0.0, 0.0), 0f)
        assertEquals(0f, tripShare(1_000.0, Double.NaN), 0f)
    }

    @Test
    fun partsOfASecondOnBothSidesCanMakeTheNextMinute() {
        // 17:05:59.900 with 60.9 s left ends at 17:07:00.800.
        val now = (17 * 3_600 + 5 * 60 + 59) * 1_000L + 900
        assertEquals(17 * 60 + 7L, arrivalMinute(now, 60.9))
        assertEquals(17 * 60 + 5L, arrivalMinute(now, Double.NaN))
    }

    @Test
    fun aClockWithNoRoomLeavesOutTheHalfOfTheDay() {
        assertEquals("h:mm", "h:mm\u202fa".withoutDayHalf())
        assertEquals("h:mm", "ah:mm".withoutDayHalf())
        assertEquals("HH:mm", "HH:mm".withoutDayHalf())
    }
}
