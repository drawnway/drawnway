package app.drawnway

import app.drawnway.core.CameraAhead
import app.drawnway.core.CameraKind
import app.drawnway.core.DistanceUnit
import app.drawnway.core.DriveState
import app.drawnway.core.HazardAhead
import app.drawnway.core.HazardKind
import app.drawnway.core.NearbyKind
import app.drawnway.core.NearbyPlace
import app.drawnway.core.NextTurn
import app.drawnway.core.OwnAlertAhead
import app.drawnway.core.OwnAlertKind
import app.drawnway.core.Point
import app.drawnway.core.ShownDistance
import app.drawnway.core.Sign
import app.drawnway.ui.speedKnown
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.TimeZone

class GuidanceNoticeTest {
    private val driving = UiState(phase = Phase.Driving)

    private fun fix(
        distance: Double,
        offRoute: Boolean = false,
        turnTowardDeg: Double? = null,
    ) = DriveState(
        position = Point(0.0, 0.0),
        bearingDeg = 0.0,
        speedKph = 40.0,
        remainingM = 900.0,
        timeLeftS = 90.0,
        next = NextTurn(Sign.LEFT, null, null, distance, then = null, tricky = null).takeIf { turnTowardDeg == null },
        turnTowardDeg = turnTowardDeg,
        speeding = false,
        camera = null,
        zone = null,
        ahead = null,
        offRoute = offRoute,
        offRouteByM = null,
        confident = true,
    )

    private val now = 1_000_000L * 60_000L

    // 90 s from [now], which is on a whole minute.
    private val arrival = 1_000_001L

    private fun notice(
        state: UiState,
        fix: DriveState?,
    ) = guidanceNotice(state, fix, ::tens, now)

    private fun shown(meters: Double) = tens(meters, Preferences())

    @Test
    fun aTurnShowsItsSignItsDistanceAndTheArrival() {
        assertEquals(
            GuidanceNotice(
                R.string.sign_left,
                R.drawable.ic_sign_left,
                distance = shown(40.0),
                left = shown(900.0),
                arrival = arrival,
            ),
            notice(driving, fix(40.0)),
        )
    }

    @Test
    fun onATripStraightToAPlaceTheNoticeSaysHowFarThePlaceIs() {
        assertEquals(
            GuidanceNotice(R.string.navigation_active, left = shown(900.0), arrival = arrival),
            notice(driving, fix(distance = 0.0, turnTowardDeg = 90.0)),
        )
        assertNull(notice(driving, fix(30.0).copy(next = null, timeLeftS = null))?.arrival)
    }

    @Test
    fun aCameraAheadIsNamedWithItsDistanceWhereTheLawAllows() {
        val near = fix(40.0).copy(camera = CameraAhead(CameraKind.SPEED, distanceM = 301.0, limitKph = null))
        assertEquals(CameraNotice(shown(300.0)), notice(driving, near)?.camera)
        val zone = fix(40.0).copy(camera = CameraAhead(CameraKind.SPEED, distanceM = null, limitKph = null))
        assertEquals(CameraNotice(null), notice(driving, zone)?.camera)
        val redLight = fix(40.0).copy(camera = CameraAhead(CameraKind.RED_LIGHT, distanceM = 301.0, limitKph = null))
        assertEquals(CameraNotice(shown(300.0), redLight = true), notice(driving, redLight)?.camera)
    }

    @Test
    fun aBumpOrCrossingIsHiddenOnlyByANearerCamera() {
        val bump = HazardAhead(HazardKind.SPEED_BUMP, distanceM = 121.0, lengthM = null)
        val far = CameraAhead(CameraKind.SPEED, distanceM = 301.0, limitKph = null)
        val camera = far.copy(distanceM = 60.0)
        val asFar = far.copy(distanceM = 121.0)
        assertEquals(RoadAhead.Hazard(bump), roadAhead(null, bump, null))
        assertEquals(RoadAhead.Hazard(bump), roadAhead(far, bump, null))
        assertEquals(RoadAhead.Camera(camera), roadAhead(camera, bump, null))
        assertEquals(RoadAhead.Camera(asFar), roadAhead(asFar, bump, null))
        assertEquals(HazardNotice(HazardKind.SPEED_BUMP, shown(120.0)), notice(driving, fix(40.0).copy(hazard = bump))?.hazard)
        assertNull(notice(driving, fix(40.0).copy(camera = camera, hazard = bump))?.hazard)
    }

    @Test
    fun aMarkOfTheDriverIsHiddenOnlyByANearerCamera() {
        val hole = OwnAlertAhead(id = 1uL, kind = OwnAlertKind.HOLE, distanceM = 60.0)
        val far = CameraAhead(CameraKind.SPEED, distanceM = 600.0, limitKph = null)
        val nearer = far.copy(distanceM = 40.0)
        assertEquals(RoadAhead.Own(hole), roadAhead(far, null, hole))
        assertEquals(RoadAhead.Camera(nearer), roadAhead(nearer, null, hole))
        assertEquals(RoadAhead.Own(hole), roadAhead(far.copy(distanceM = null), null, hole))
        assertEquals(RoadAhead.Own(hole), roadAhead(null, null, hole))
        assertEquals(RoadAhead.Camera(far), roadAhead(far, null, null))
        assertNull(roadAhead(null, null, null))
    }

    @Test
    fun aCameraOnlyNearTheRouteDoesNotHideAMarkOfTheDriver() {
        val hole = OwnAlertAhead(id = 1uL, kind = OwnAlertKind.HOLE, distanceM = 60.0)
        val beside = CameraAhead(CameraKind.SPEED, distanceM = 40.0, limitKph = null, near = true)
        assertEquals(RoadAhead.Own(hole), roadAhead(beside, null, hole))
    }

    @Test
    fun ofABumpOfTheMapAndAMarkOfTheDriverTheNearerIsTold() {
        val bump = HazardAhead(HazardKind.SPEED_BUMP, distanceM = 121.0, lengthM = null)
        val hole = OwnAlertAhead(id = 1uL, kind = OwnAlertKind.HOLE, distanceM = 60.0)
        val told = notice(driving, fix(40.0).copy(hazard = bump, own = hole))
        assertNull(told?.hazard)
        assertEquals(OwnAlertNotice(OwnAlertKind.HOLE, shown(60.0)), told?.own)
        assertEquals(AlertLine(R.string.notice_own_hole, shown(60.0)), told?.let(::alertLine))
        assertEquals(RoadAhead.Hazard(bump), roadAhead(null, bump, hole.copy(distanceM = 121.0)))
    }

    @Test
    fun aStretchWhereSpeedIsCheckedHidesNothingOnTheRoad() {
        val bump = HazardAhead(HazardKind.SPEED_BUMP, distanceM = 121.0, lengthM = null)
        val zone = CameraAhead(CameraKind.SPEED, distanceM = null, limitKph = null)
        assertEquals(RoadAhead.Hazard(bump), roadAhead(zone, bump, null))
        val both =
            GuidanceNotice(
                R.string.navigation_active,
                camera = CameraNotice(null),
                hazard = HazardNotice(HazardKind.SPEED_BUMP, shown(120.0)),
            )
        assertEquals(AlertLine(R.string.notice_bump, shown(120.0)), alertLine(both))
    }

    @Test
    fun theNotificationLineNamesTheCameraOrElseWhatIsOnTheRoad() {
        val plain = GuidanceNotice(R.string.navigation_active)
        assertNull(alertLine(plain))
        val crossing = plain.copy(hazard = HazardNotice(HazardKind.LEVEL_CROSSING, shown(200.0)))
        assertEquals(AlertLine(R.string.notice_crossing, shown(200.0)), alertLine(crossing))
        val bump = plain.copy(hazard = HazardNotice(HazardKind.SPEED_BUMP, shown(100.0)))
        assertEquals(AlertLine(R.string.notice_bump, shown(100.0)), alertLine(bump))
        val unpaved = plain.copy(hazard = HazardNotice(HazardKind.UNPAVED, shown(150.0)))
        assertEquals(AlertLine(R.string.notice_unpaved, shown(150.0)), alertLine(unpaved))
        val setts = plain.copy(hazard = HazardNotice(HazardKind.ROUGH_PAVING, shown(150.0)))
        assertEquals(AlertLine(R.string.notice_rough_paving, shown(150.0)), alertLine(setts))
        val camera = plain.copy(camera = CameraNotice(shown(300.0)))
        assertEquals(AlertLine(R.string.notice_camera, shown(300.0)), alertLine(camera))
        assertEquals(AlertLine(R.string.camera_zone, null), alertLine(plain.copy(camera = CameraNotice(null))))
        // One near the route, but not on it, waits for what is on the road.
        val near = CameraNotice(shown(300.0), near = true)
        assertEquals(AlertLine(R.string.notice_crossing, shown(200.0)), alertLine(crossing.copy(camera = near)))
        // Kept beside a camera on the route only when it is the nearer of the two.
        val farther = CameraNotice(shown(300.0))
        assertEquals(AlertLine(R.string.notice_crossing, shown(200.0)), alertLine(crossing.copy(camera = farther)))
        assertEquals(AlertLine(R.string.notice_camera_near, shown(300.0)), alertLine(plain.copy(camera = near)))
    }

    @Test
    fun aPausedAnArrivedAndAWaitingTripEachSayTheirOwnThing() {
        assertEquals(
            GuidanceNotice(R.string.paused, R.drawable.ic_pause, note = R.string.notice_paused, paused = true),
            notice(driving.copy(paused = true), fix(40.0)),
        )
        assertEquals(
            GuidanceNotice(R.string.arrived, R.drawable.ic_sign_arrive, note = R.string.notice_arrived),
            notice(UiState(Phase.Arrived), fix(40.0)),
        )
        assertEquals(GuidanceNotice(R.string.waiting_for_gps, note = R.string.notice_waiting), notice(driving, null))
    }

    @Test
    fun theVoiceAndTheLockScreenChoicesReachTheNotice() {
        val state = driving.copy(preferences = Preferences(muted = true, overLockScreen = false))
        val notice = notice(state, fix(40.0))
        assertEquals(true, notice?.muted)
        assertEquals(false, notice?.overLock)
    }

    @Test
    fun eachSignHasItsPicture() {
        assertEquals(R.drawable.ic_sign_u_turn, signDrawable(Sign.U_TURN))
        assertEquals(signDrawable(Sign.KEEP_RIGHT), signDrawable(Sign.SLIGHT_RIGHT))
        assertEquals(
            10,
            Sign.entries
                .map(::signDrawable)
                .toSet()
                .size,
        )
    }

    @Test
    fun aFixThatChangesNoTextPublishesNothing() =
        runTest {
            val fixes = MutableStateFlow<DriveState?>(fix(82.0))
            val notices = mutableListOf<GuidanceNotice>()
            backgroundScope.launch { guidanceNotices(MutableStateFlow(driving), fixes, ::tens) { now }.toList(notices) }
            testScheduler.runCurrent()
            fixes.value = fix(81.0).copy(speedKph = 50.0, bearingDeg = 3.0, timeLeftS = 91.0)
            testScheduler.runCurrent()
            assertEquals(1, notices.size)
        }

    @Test
    fun aZoneBorderWritesTheArrivalAgain() =
        runTest {
            val before = TimeZone.getDefault()
            try {
                TimeZone.setDefault(TimeZone.getTimeZone("America/Sao_Paulo"))
                val fixes = MutableStateFlow<DriveState?>(fix(82.0))
                val notices = mutableListOf<GuidanceNotice>()
                backgroundScope.launch { guidanceNotices(MutableStateFlow(driving), fixes, ::tens) { now }.toList(notices) }
                testScheduler.runCurrent()
                TimeZone.setDefault(TimeZone.getTimeZone("America/Cuiaba"))
                fixes.value = fix(81.0)
                testScheduler.runCurrent()
                assertEquals(listOf("America/Sao_Paulo", "America/Cuiaba"), notices.map { it.arrivalZone?.id })
                assertEquals(notices[0].arrival, notices[1].arrival)
            } finally {
                TimeZone.setDefault(before)
            }
        }

    @Test
    fun aRouteWithALengthShowsHowMuchOfItIsBehind() {
        val route = LoadedRoute(name = "Loop", lengthMeters = 1_200.0, turns = 3, line = emptyList())
        // 900 m of 1200 m to go: a quarter is behind, five steps of twenty.
        assertEquals(5, guidanceNotice(driving.copy(route = route), fix(40.0), ::tens)?.progress)
        assertEquals(5, guidanceNotice(driving.copy(route = route), fix(40.0).copy(next = null), ::tens)?.progress)
        // Straight to a place there is no length to measure by, and off the route no bar is shown.
        val toPlace = route.copy(toPlace = Point(1.0, 1.0))
        assertNull(guidanceNotice(driving.copy(route = toPlace), fix(0.0, turnTowardDeg = 90.0), ::tens)?.progress)
        assertNull(guidanceNotice(driving.copy(route = route), fix(40.0, offRoute = true), ::tens)?.progress)
        assertEquals(0, tripProgress(1_200.0, 5_000.0))
        assertEquals(PROGRESS_STEPS, tripProgress(1_200.0, -3.0))
        assertNull(tripProgress(0.0, 10.0))
        assertNull(tripProgress(1_200.0, Double.NaN))
    }

    @Test
    fun onTheWayToAChargerNobodyIsSentBackToTheRoute() {
        val charger = NearbyPlace("Fast", NearbyKind.CHARGING, Point(0.0, 0.005), 500.0, 40.0, null, null, null)
        val off = notice(driving.copy(charger = charger), fix(60.0, offRoute = true))

        assertEquals(R.string.ev_way_yet, off?.note)
    }

    @Test
    fun aDeviationTakesPrecedenceOverTheUpcomingTurn() {
        assertEquals(
            GuidanceNotice(R.string.off_route, R.drawable.ic_warning, distance = shown(60.0), note = R.string.notice_off_route),
            notice(driving, fix(40.0, offRoute = true).copy(offRouteByM = 61.0)),
        )
    }

    @Test
    fun noNoticeOutsideAnActiveTripEvenWithAStaleFix() {
        for (phase in Phase.entries.filterNot { it == Phase.Driving || it == Phase.Arrived }) {
            assertNull(guidanceNotice(UiState(phase), fix(30.0), ::tens))
        }
    }

    @Test
    fun languageChangesRefreshTheNoticeOnlyWhenItsEffectiveLocalesChange() =
        runTest {
            val state = MutableStateFlow(driving)
            val device = MutableStateFlow("en-US,es")
            val emitted = mutableListOf<String>()
            backgroundScope.launch { notificationLocaleTags(state, device).toList(emitted) }
            testScheduler.runCurrent()
            device.value = "es,en-US"
            testScheduler.runCurrent()
            state.value = driving.copy(preferences = Preferences(language = AppLanguage.PortugueseBrazil))
            testScheduler.runCurrent()
            device.value = "zh-CN,en-US"
            state.value = state.value.copy(voiceMissing = true)
            testScheduler.runCurrent()
            state.value = driving
            testScheduler.runCurrent()
            assertEquals(listOf("en-US,es", "es,en-US", "pt-BR", "zh-CN,en-US"), emitted)
        }

    @Test
    fun onlyVisibleChangesArePublishedAndArrivalEndsCollection() =
        runTest {
            val state = MutableStateFlow(driving)
            val fixes = MutableStateFlow<DriveState?>(null)
            val notices = mutableListOf<GuidanceNotice>()
            val collector = launch { guidanceNotices(state, fixes, ::tens) { now }.toList(notices) }
            testScheduler.runCurrent()
            for (distance in listOf(82.0, 81.0, 70.0)) {
                fixes.value = fix(distance)
                testScheduler.runCurrent()
            }
            state.value = driving.copy(phase = Phase.Arrived)
            collector.join()
            assertEquals(
                listOf(
                    waitingNotice(Preferences()),
                    notice(driving, fix(80.0)),
                    notice(driving, fix(70.0)),
                    GuidanceNotice(R.string.arrived, R.drawable.ic_sign_arrive, note = R.string.notice_arrived),
                ),
                notices,
            )
        }

    @Test
    fun stoppingEndsCollectionWithoutAnArrivalNotice() =
        runTest {
            val state = MutableStateFlow(driving)
            val notices = mutableListOf<GuidanceNotice>()
            val collector = launch { guidanceNotices(state, MutableStateFlow(null), ::tens).toList(notices) }
            testScheduler.runCurrent()
            state.value = driving.copy(phase = Phase.Ready)
            collector.join()
            assertEquals(listOf(waitingNotice(Preferences())), notices)
        }

    @Test
    fun aStartWithNoRouteReadyEndsAtOnce() =
        runTest {
            val notices = guidanceNotices(MutableStateFlow(UiState(Phase.Idle)), MutableStateFlow(null)).toList()
            assertEquals(emptyList<GuidanceNotice>(), notices)
        }

    @Test
    fun aLostSignalIsWhatTheNotificationSaysUntilItIsBack() {
        val lost = UiState(phase = Phase.Driving, signalLost = true)
        val notice = guidanceNotice(lost, null, { _, _ -> error("no distance is shown") })
        assertEquals(GuidanceNotice(R.string.signal_lost_title, note = R.string.signal_lost), notice)
        val weak = guidanceNotice(lost.copy(signalWeak = true), null, { _, _ -> error("no distance is shown") })
        assertEquals(GuidanceNotice(R.string.signal_weak_title, note = R.string.signal_weak_note), weak)
    }

    @Test
    fun aSpeedIsShownOnlyWhileItIsKnown() {
        val moving = fix(40.0)
        assertEquals(40.0, speedKnown(moving, signalLost = false))
        assertNull(speedKnown(moving, signalLost = true))
        // A position refused or not believed yet leaves the speed of an earlier one.
        assertNull(speedKnown(moving.copy(confident = false), signalLost = false))
    }
}

/** Stands in for the core's rounding, which the JVM tests cannot load: whole tens of meters. */
private fun tens(
    meters: Double,
    @Suppress("UNUSED_PARAMETER") preferences: Preferences,
): ShownDistance = ShownDistance(amount = Math.round(meters / 10) * 10.0, decimals = 0u, unit = DistanceUnit.METERS)
