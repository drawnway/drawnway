package app.drawnway

import app.drawnway.core.DistanceUnit
import app.drawnway.core.DriveState
import app.drawnway.core.NextTurn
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
        next = NextTurn(Sign.LEFT, null, null, distance).takeIf { turnTowardDeg == null },
        turnTowardDeg = turnTowardDeg,
        speeding = false,
        camera = null,
        offRoute = offRoute,
        offRouteByM = null,
        confident = true,
    )

    @Test
    fun onATripStraightToAPlaceTheNoticeSaysHowFarThePlaceIs() {
        assertEquals(
            GuidanceNotice(R.string.navigation_active, tens(900.0, driving.preferences)),
            guidanceNotice(driving, fix(distance = 0.0, turnTowardDeg = 90.0), ::tens),
        )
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
    fun waitingForGpsUntilTheFirstFix() {
        assertEquals(GuidanceNotice(R.string.waiting_for_gps), guidanceNotice(driving, null, ::tens))
    }

    @Test
    fun aDeviationTakesPrecedenceOverTheUpcomingTurn() {
        assertEquals(GuidanceNotice(R.string.off_route), guidanceNotice(driving, fix(40.0, offRoute = true), ::tens))
    }

    @Test
    fun aFixWithoutATurnShowsTheRemainingDistance() {
        val notice = guidanceNotice(driving, fix(30.0).copy(next = null), ::tens)
        assertEquals(GuidanceNotice(R.string.navigation_active, tens(900.0, Preferences())), notice)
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
            val collector = launch { guidanceNotices(state, fixes, ::tens).toList(notices) }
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
                    GuidanceNotice(R.string.sign_left, tens(80.0, Preferences()), tens(900.0, Preferences())),
                    GuidanceNotice(R.string.sign_left, tens(70.0, Preferences()), tens(900.0, Preferences())),
                    GuidanceNotice(R.string.arrived),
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
            assertEquals(listOf(GuidanceNotice(R.string.waiting_for_gps)), notices)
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
        assertEquals(GuidanceNotice(R.string.signal_lost_title), guidanceNotice(lost, null) { _, _ -> error("no distance is shown") })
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
