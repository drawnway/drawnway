package app.drawnway

import app.drawnway.core.ChargerNeeds
import app.drawnway.core.DriveState
import app.drawnway.core.LiveCharge
import app.drawnway.core.Point
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ElectricDriveTest {
    /** Loses one percent at each position. */
    private class Meter(
        private var percent: Double,
    ) : TripMeter {
        private fun live() = LiveCharge(percent, percent, false, false, 0.0, null)

        override fun moved(
            at: Point,
            alongM: Double,
            offRoute: Boolean,
        ): LiveCharge {
            percent--
            return live()
        }

        override fun correct(percent: Double): LiveCharge = live()

        override fun chargers(
            answer: ByteArray,
            needs: ChargerNeeds,
        ): LiveCharge = live()

        override fun giveUp(at: Point): LiveCharge = live()

        override fun ratio(left: Double): Double = 1.0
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
    ) {
        val state = MutableStateFlow(driving(demo))
        val drive = MutableStateFlow<DriveState?>(null)
        val charge = ChargeActions(startPercent = 40)
        val kept = mutableListOf<Int>()
        private val dispatcher = StandardTestDispatcher(scope.testScheduler)
        val electric =
            ElectricDrive(
                state,
                drive,
                charge,
                ElectricOutside({}, {}, {}, { _, _ -> }, {}, { kept += it }),
                scope.backgroundScope,
                DriveDispatchers(dispatcher, dispatcher, dispatcher, dispatcher),
            ) { _, battery, _, _ -> Meter(battery.nowPercent) }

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
