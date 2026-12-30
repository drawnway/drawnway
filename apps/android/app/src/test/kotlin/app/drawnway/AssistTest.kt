package app.drawnway

import app.drawnway.core.CameraAhead
import app.drawnway.core.CameraKind
import app.drawnway.core.HazardAhead
import app.drawnway.core.HazardKind
import app.drawnway.core.Point
import app.drawnway.core.RoadChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class AssistTest {
    private fun choice() = RoadChoice(ByteArray(0), listOf(Point(0.0, 0.0), Point(0.0, 1.0)), 60.0, 100.0, false, false, emptyList())

    @Test
    fun theHelpsOfTheRoadAreOnByDefaultAndKeptInTheBackup() {
        val fresh = preferencesOf(emptyMap())
        assertTrue(
            fresh.camerasOnlyOver && fresh.nearbyCameraAlerts && fresh.timedLimits && fresh.lowEmissionAlerts && fresh.schoolAlerts &&
                fresh.tollAlerts &&
                fresh.sunGlareAlerts &&
                fresh.litStreets &&
                fresh.localNames &&
                fresh.leavingSaid,
        )
        val off =
            Preferences(
                nearbyCameraAlerts = false,
                camerasOnlyOver = false,
                timedLimits = false,
                lowEmissionAlerts = false,
                schoolAlerts = false,
                tollAlerts = false,
                sunGlareAlerts = false,
                localNames = false,
                leavingSaid = false,
                litStreets = false,
                preferLit = true,
            )
        assertEquals(off, preferencesOf(off.toValues()))
        assertEquals(off, preferencesOf(emptyMap(), kept = off))
        assertTrue(PREFERENCE_KEYS.containsAll(ASSIST_KEYS))
    }

    @Test
    fun theRulesAreWantedWhileEitherSwitchIsOnAndASwitchOfTheirsAsksAgain() {
        assertTrue(Preferences(timedLimits = false).wantsRoadRules())
        assertTrue(Preferences(lowEmissionAlerts = false).wantsRoadRules())
        assertTrue(Preferences(timedLimits = false, lowEmissionAlerts = false).wantsRoadRules())
        val schools = Preferences(timedLimits = false, lowEmissionAlerts = false, tollAlerts = false)
        assertTrue(schools.wantsRoadRules())
        val none = schools.copy(schoolAlerts = false)
        assertFalse(none.wantsRoadRules())
        assertFalse(none.asksOfRoadside() == Preferences().asksOfRoadside())
        assertFalse(Preferences(sunGlareAlerts = false).roadAlertSwitches() == Preferences().roadAlertSwitches())
        assertFalse(Preferences(leavingSaid = false).roadAlertSwitches() == Preferences().roadAlertSwitches())
    }

    @Test
    fun theOffsetOfTheClockFollowsTheZoneAndItsSummerTime() {
        val winter = Instant.parse("2026-01-15T12:00:00Z").toEpochMilli()
        val summer = Instant.parse("2026-07-15T12:00:00Z").toEpochMilli()
        assertEquals(60.toShort(), utcOffsetMinutes(winter, ZoneId.of("Europe/Paris")))
        assertEquals(120.toShort(), utcOffsetMinutes(summer, ZoneId.of("Europe/Paris")))
        assertEquals((-180).toShort(), utcOffsetMinutes(summer, ZoneId.of("America/Sao_Paulo")))
        assertEquals(345.toShort(), utcOffsetMinutes(summer, ZoneId.of("Asia/Kathmandu")))
    }

    @Test
    fun aCameraNearTheRouteIsSaidToBeNearWithNoSpeedAndHidesNoHazard() {
        val camera = CameraAhead(CameraKind.SPEED, distanceM = 50.0, limitKph = 60u, near = true)
        val bump = HazardAhead(HazardKind.SPEED_BUMP, distanceM = 100.0, lengthM = null)
        val onRoute = camera.copy(near = false)
        assertEquals(RoadAhead.Hazard(bump), roadAhead(camera, bump, null))
        assertEquals(RoadAhead.Camera(onRoute), roadAhead(onRoute, bump, null))
    }

    @Test
    fun theBetterLitRouteIsMarkedUnlessTheRoutesHaveChanged() {
        val offered = listOf(choice(), choice())
        val plan = RoadPlan(choices = offered)
        val marked = plan.wellLitAt(plan, 1)
        assertSame(offered[1], marked.wellLit)
        assertEquals(0, marked.selected)
        assertNull(plan.wellLitAt(plan.copy(choices = listOf(choice())), 0).wellLit)
    }

    @Test
    fun theBetterLitRouteIsChosenOnlyWhenAskedForAndNotAgainstThePickOfTheDriver() {
        val asked = RoadPlan(choices = listOf(choice(), choice(), choice()))

        assertEquals(0, asked.wellLitAt(asked, 1).selected)
        assertEquals(1, asked.wellLitAt(asked, 1, take = true).selected)
        assertEquals(2, asked.selecting(2).wellLitAt(asked, 1, take = true).selected)
        // While places flood, the driest stays chosen.
        val wet = asked.copy(drier = asked.choices[0])
        assertEquals(0, wet.wellLitAt(wet, 1, take = true).selected)
        // A tap on the one already marked is a pick too.
        assertEquals(0, asked.copy(byDriver = true).wellLitAt(asked, 1, take = true).selected)
    }
}
