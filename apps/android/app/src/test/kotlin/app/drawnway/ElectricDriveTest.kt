package app.drawnway

import app.drawnway.core.ChargerAhead
import app.drawnway.core.ChargerNeeds
import app.drawnway.core.DriveState
import app.drawnway.core.LiveCharge
import app.drawnway.core.NearbyKind
import app.drawnway.core.NearbyPlace
import app.drawnway.core.Point
import app.drawnway.core.RouteHeights
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.coroutines.CoroutineContext

class ElectricDriveTest {
    /** Loses one percent at each position after the first. */
    private class Meter(
        private var percent: Double,
        private var next: ChargerAhead? = null,
        /** What an answer of the map service tells it. */
        private val found: ChargerAhead? = next,
        private val log: MutableList<String> = mutableListOf(),
    ) : TripMeter {
        private var along: Double? = null

        override fun close() {
            log += "close"
        }

        private fun live() = LiveCharge(percent, percent, false, false, along ?: 0.0, next)

        override fun moved(
            at: Point,
            alongM: Double,
            offRoute: Boolean,
        ): LiveCharge {
            if (along != null) percent--
            along = alongM
            return live()
        }

        override fun correct(percent: Double): LiveCharge {
            this.percent = percent
            return live()
        }

        override fun chargers(
            answer: ByteArray,
            needs: ChargerNeeds,
        ): LiveCharge {
            next = found
            log += "chargers"
            return live()
        }

        override fun ground(
            heights: RouteHeights?,
            roads: ByteArray?,
        ): LiveCharge {
            log += "ground"
            return live()
        }

        override fun giveUp(at: Point): LiveCharge {
            log += "give up"
            next = null
            return live()
        }

        override fun ratio(left: Double): Double = 1.0
    }

    /** Work that waits until it is told to run. */
    private class Held : CoroutineDispatcher() {
        private val waiting = ArrayDeque<Runnable>()

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            waiting += block
        }

        fun run() {
            while (waiting.isNotEmpty()) waiting.removeFirst().run()
        }
    }

    private fun driving(demo: Boolean) =
        UiState(
            phase = Phase.Driving,
            demo = demo,
            route =
                LoadedRoute(
                    name = null,
                    lengthMeters = 1_000.0,
                    turns = 0,
                    line = listOf(Point(0.0, 0.0), Point(0.0, 0.01)),
                    load = 1uL,
                ),
            preferences =
                Preferences(
                    electricCar =
                        ElectricCar(
                            on = true,
                            measures =
                                mapOf(BatteryMeasure.Capacity to 40.0, BatteryMeasure.Consumption to 15.5, BatteryMeasure.Power to 50.0),
                        ),
                ),
        )

    private fun after(meters: Double) =
        DriveState(
            position = Point(0.0, meters / 111_195.0),
            bearingDeg = 0.0,
            speedKph = 40.0,
            remainingM = 1_000.0 - meters,
            timeLeftS = null,
            next = null,
            turnTowardDeg = null,
            speeding = false,
            camera = null,
            zone = null,
            ahead = null,
            offRoute = false,
            offRouteByM = 0.0,
            confident = true,
            reroutes = false,
        )

    private inner class Trip(
        demo: Boolean,
        scope: TestScope,
        next: ChargerAhead? = null,
        found: ChargerAhead? = next,
        compute: CoroutineDispatcher = StandardTestDispatcher(scope.testScheduler),
    ) {
        /** What the meter was asked. */
        val asked = mutableListOf<String>()
        val state = MutableStateFlow(driving(demo))
        val drive = MutableStateFlow<DriveState?>(null)
        val charge =
            ChargeActions(
                service = { byteArrayOf(1) },
                heights = KeptHeights { RouteHeights(emptyList(), 0.0, 0.0) },
                startPercent = 40,
            )
        val kept = mutableListOf<Int>()
        var waysAsked = 0
        val told = mutableListOf<String>()
        private val dispatcher = StandardTestDispatcher(scope.testScheduler)
        val electric =
            ElectricDrive(
                state,
                drive,
                charge,
                ElectricOutside({}, { told += "stop $it" }, { waysAsked++ }, state::showCharger, {}, { kept += it }, { told += "drop" }),
                scope.backgroundScope,
                DriveDispatchers(dispatcher, dispatcher, dispatcher, compute),
            ) { _, battery, _, _ -> Meter(battery.nowPercent, next, found, asked) }

        fun go(scope: TestScope) {
            electric.follow()
            scope.testScheduler.runCurrent()
            repeat(4) { step ->
                drive.value = after(step * 100.0)
                scope.testScheduler.runCurrent()
            }
        }
    }

    @Test
    fun theChargeLeftIsKeptForATripTakenUpLater() =
        runTest {
            val trip = Trip(demo = false, this)
            trip.go(this)
            assertEquals(37, trip.charge.percent.value)
            assertEquals(37, trip.kept.last())
            trip.state.value = trip.state.value.copy(phase = Phase.Ready)
            testScheduler.runCurrent()
            assertEquals("the next plan starts from it", 37, trip.charge.percent.value)
        }

    /** What every screen reads to name the charger and not the route. */
    @Test
    fun theStateTellsOfTheChargerUntilTheDriverTurnsBackOrTheTripEnds() =
        runTest {
            val place = NearbyPlace("Fast", NearbyKind.CHARGING, Point(0.0, 0.005), 500.0, 40.0, null, null, null)
            val trip = Trip(demo = false, this, ChargerAhead(place, Point(0.0, 0.005), 30.0))
            trip.go(this)
            assertFalse(trip.state.value.toCharger)

            trip.electric.actions.go()
            assertTrue(trip.state.value.toCharger)
            trip.electric.actions.back()
            assertFalse(trip.state.value.toCharger)

            trip.electric.actions.go()
            trip.state.value = trip.state.value.copy(phase = Phase.Ready, route = null)
            testScheduler.runCurrent()
            assertFalse("the next trip starts without it", trip.state.value.toCharger)
        }

    @Test
    fun turningTheElectricCarOffOnTheWayToAChargerLetsGoOfIt() =
        runTest {
            val place = NearbyPlace("Fast", NearbyKind.CHARGING, Point(0.0, 0.005), 500.0, 40.0, null, null, null)
            val trip = Trip(demo = false, this, ChargerAhead(place, Point(0.0, 0.005), 30.0))
            trip.go(this)
            trip.electric.actions.go()

            val now = trip.state.value
            trip.state.value = now.copy(preferences = now.preferences.copy(electricCar = ElectricCar(on = false)))
            trip.drive.value = after(450.0)
            testScheduler.runCurrent()

            assertFalse(trip.state.value.toCharger)
            assertEquals("to the charger, and then back to the line", 2, trip.waysAsked)
        }

    @Test
    fun chargersFoundAfterLeavingAreKnownOnTheWay() =
        runTest {
            val place = NearbyPlace("Fast", NearbyKind.CHARGING, Point(0.0, 0.005), 500.0, 40.0, null, null, null)
            val trip = Trip(demo = false, this, found = ChargerAhead(place, Point(0.0, 0.005), 30.0))
            trip.go(this)
            assertNull(
                trip.electric.view.value.live
                    ?.next,
            )

            trip.charge.chargers(
                trip.state.value.route!!
                    .line,
            )
            testScheduler.runCurrent()
            assertEquals(
                place,
                trip.electric.view.value.live
                    ?.next
                    ?.place,
            )
            trip.electric.actions.go()
            assertEquals(place, trip.electric.view.value.target)
        }

    /** The meter lives in the core: asked once it is closed, it takes the app down. */
    @Test
    fun aMeterIsAskedNothingOnceItIsClosed() =
        runTest {
            val later = Held()
            val trip = Trip(demo = false, this, compute = later)
            trip.electric.follow()
            testScheduler.runCurrent()
            trip.drive.value = after(0.0)
            testScheduler.runCurrent()
            later.run()
            testScheduler.runCurrent()

            val line =
                trip.state.value.route!!
                    .line
            trip.charge.chargers(line)
            testScheduler.runCurrent()
            // The answer for another line comes while the first is being told.
            trip.charge.chargers(line.reversed())
            testScheduler.runCurrent()
            trip.state.value = trip.state.value.copy(phase = Phase.Ready)
            testScheduler.runCurrent()
            later.run()

            assertEquals(listOf("close"), trip.asked)
        }

    /** What was used until then is what the car is learned from, and is in this meter only. */
    @Test
    fun hillsCountedOnTheWayAreToldToTheSameMeter() =
        runTest {
            val trip = Trip(demo = false, this)
            trip.go(this)

            trip.charge.heights.ask(
                trip.state.value.route!!
                    .line,
            )
            testScheduler.runCurrent()
            trip.drive.value = after(500.0)
            testScheduler.runCurrent()

            assertEquals(listOf("ground"), trip.asked)
            assertEquals(36, trip.charge.percent.value)
        }

    @Test
    fun hillsCountedWhileTheMeterIsMadeAreToldToItToo() =
        runTest {
            val later = Held()
            val trip = Trip(demo = false, this, compute = later)
            trip.electric.follow()
            testScheduler.runCurrent()
            trip.drive.value = after(0.0)
            testScheduler.runCurrent()

            trip.charge.heights.ask(
                trip.state.value.route!!
                    .line,
            )
            testScheduler.runCurrent()
            repeat(3) {
                later.run()
                testScheduler.runCurrent()
            }

            assertEquals(listOf("ground"), trip.asked)
        }

    @Test
    fun aTripTakenUpHalfwayIsToldFromThere() =
        runTest {
            val trip = Trip(demo = false, this)
            trip.electric.follow()
            testScheduler.runCurrent()
            trip.drive.value = after(600.0)
            testScheduler.runCurrent()

            assertEquals(
                600.0,
                trip.electric.view.value.live
                    ?.alongM,
            )
        }

    /** A car changed on the way needs another meter, which knows nothing of what the driver said. */
    @Test
    fun anotherMeterKeepsTheChargeAndTheChargersGivenUp() =
        runTest {
            val place = NearbyPlace("Fast", NearbyKind.CHARGING, Point(0.0, 0.005), 500.0, 40.0, null, null, null)
            val trip = Trip(demo = false, this, ChargerAhead(place, Point(0.0, 0.005), 30.0))
            trip.go(this)
            trip.electric.actions.go()
            trip.electric.actions.taken()
            trip.asked.clear()

            val now = trip.state.value
            val car = now.preferences.electricCar
            val thirstier = car.copy(measures = car.measures + (BatteryMeasure.Consumption to 20.0))
            trip.state.value = now.copy(preferences = now.preferences.copy(electricCar = thirstier))
            trip.drive.value = after(500.0)
            testScheduler.runCurrent()

            assertEquals(listOf("close", "give up"), trip.asked)
            assertEquals(
                37.0,
                trip.electric.view.value.live
                    ?.nowPercent,
            )
            assertNull(
                trip.electric.view.value.live
                    ?.next,
            )
        }

    /** The driver says what the car shows while the answer about the chargers is read. */
    @Test
    fun anAnswerOnItsWayDoesNotUndoWhatTheDriverSaid() =
        runTest {
            val later = Held()
            val trip = Trip(demo = false, this, compute = later)
            trip.electric.follow()
            testScheduler.runCurrent()
            trip.drive.value = after(0.0)
            testScheduler.runCurrent()
            later.run()
            testScheduler.runCurrent()
            trip.drive.value = after(100.0)
            testScheduler.runCurrent()

            trip.electric.actions.go()
            testScheduler.runCurrent()
            // Read by now, and not told yet.
            later.run()
            trip.electric.actions.set(20)
            testScheduler.runCurrent()
            later.run()
            testScheduler.runCurrent()

            assertEquals(20, trip.charge.percent.value)
            assertFalse(trip.electric.view.value.asking)
        }

    @Test
    fun aChargerGivenUpWithNoOtherIsNotFollowedAnyMore() =
        runTest {
            val place = NearbyPlace("Fast", NearbyKind.CHARGING, Point(0.0, 0.005), 500.0, 40.0, null, null, null)
            val trip = Trip(demo = false, this, ChargerAhead(place, Point(0.0, 0.005), 30.0))
            trip.go(this)
            trip.electric.actions.go()
            trip.told.clear()

            trip.electric.actions.taken()

            assertTrue(trip.electric.view.value.holding)
            // The core lets go of the path held, and an answer on its way is not taken.
            assertEquals(listOf("drop", "stop true"), trip.told)
        }

    @Test
    fun theEndOfATripLeavesWhatTheDriverLookedForMeanwhile() {
        val place = NearbyPlace("Fast", NearbyKind.CHARGING, Point(0.0, 0.005), 500.0, 40.0, null, null, null)
        val state = MutableStateFlow(driving(demo = false))
        state.showCharger(state.value.route, place)
        val parking = NearbyState(state.value.route, open = true, target = NearbyTarget.Parking, asking = true)
        state.value = state.value.copy(nearby = parking)

        state.showCharger(state.value.route, null)

        assertEquals(parking, state.value.nearby)
        assertFalse(state.value.toCharger)
    }

    @Test
    fun aDemonstrationUsesNoCharge() =
        runTest {
            val trip = Trip(demo = true, this)
            trip.go(this)
            trip.state.value = trip.state.value.copy(phase = Phase.Arrived)
            testScheduler.runCurrent()
            assertEquals(40, trip.charge.percent.value)
            assertNull(trip.electric.view.value.arrivedPercent)
        }
}
