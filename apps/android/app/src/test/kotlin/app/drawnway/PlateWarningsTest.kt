package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.RestrictedZone
import app.drawnway.core.Restrictions
import app.drawnway.core.VehicleKind
import app.drawnway.core.VehicleSize
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlateWarningsTest {
    private val scope = TestScope(StandardTestDispatcher())
    private val line = listOf(Point(0.0, 0.0), Point(0.0, 0.1))
    private val route = LoadedRoute(name = null, lengthMeters = 900.0, turns = 2, line = line)
    private val state = MutableStateFlow(UiState(route = route, phase = Phase.Ready))
    private var fetched = 0
    private val checked = mutableListOf<Pair<String, Long>>()
    private val vehicles = mutableListOf<PlateVehicle>()
    private var file: ByteArray? = byteArrayOf(1)
    private var now = 1_000L

    private val warnings =
        PlateWarnings(
            state,
            rules = {
                fetched++
                file
            },
            check = { _, plate, vehicle, at ->
                checked += plate to at
                vehicles += vehicle
                Restrictions(listOf(RestrictedZone("xx", "Test zone", 0.0, 420u, 600u, 0L, false, emptyList())), emptyList(), null)
            },
            wallClock = { now },
            names = { listOf("Test zone") },
        )

    private fun watched(steps: suspend TestScope.() -> Unit) =
        scope.runTest {
            backgroundScope.launch { warnings.watch() }
            runCurrent()
            steps()
        }

    private fun TestScope.type(plate: String?) {
        state.update { it.copy(preferences = it.preferences.copy(plate = plate)) }
        runCurrent()
    }

    @Test
    fun withNoPlateNothingIsAskedFor() =
        watched {
            assertEquals(0, fetched)
            assertNull(state.value.plateNotice)
        }

    @Test
    fun withTheWarningOffNothingIsAskedFor() =
        watched {
            state.update { it.copy(preferences = Preferences(plate = "ABC1D23", plateWarnings = false)) }
            runCurrent()

            assertEquals(0, fetched)
        }

    @Test
    fun aPlateTypedIsCheckedAgainstTheOpenRoute() =
        watched {
            type("ABC1D23")

            assertEquals(listOf("ABC1D23" to 1_000L), checked)
            assertEquals(line, state.value.plateNotice?.line)

            type(null)
            assertNull(state.value.plateNotice)
        }

    @Test
    fun startAsksAgainWithTheTimeOfThen() =
        watched {
            type("ABC1D23")
            now = 5_000L
            state.update { it.copy(phase = Phase.Driving) }
            runCurrent()

            assertEquals(listOf("ABC1D23" to 1_000L, "ABC1D23" to 5_000L), checked)
        }

    @Test
    fun anotherKindOfVehicleAsksAgain() =
        watched {
            type("ABC1D23")
            state.update { it.copy(preferences = it.preferences.copy(ridden = RiddenVehicle.Motorcycle)) }
            runCurrent()

            assertEquals(listOf(PlateVehicle(VehicleKind.CAR, null), PlateVehicle(VehicleKind.MOTORCYCLE, null)), vehicles)
        }

    @Test
    fun theSizeOfALargeVehicleGoesWithTheQuestion() =
        watched {
            type("ABC1D23")
            val measures =
                mapOf(
                    VehicleMeasure.Height to 3.0,
                    VehicleMeasure.Width to 2.0,
                    VehicleMeasure.Length to 7.0,
                    VehicleMeasure.Weight to 7.5,
                )
            val large = LargeVehicle(on = true, measures = measures)
            state.update { it.copy(preferences = it.preferences.copy(largeVehicle = large)) }
            runCurrent()

            assertEquals(PlateVehicle(VehicleKind.CAR, VehicleSize(3.0, 2.0, 7.0, 7.5)), vehicles.last())
            assertEquals(2, vehicles.size)
        }

    @Test
    fun theRulesAreFetchedBeforeAnyRouteIsOpen() =
        watched {
            state.value = UiState()
            type("ABC1D23")

            assertEquals(1, fetched)
            assertEquals(emptyList<Pair<String, Long>>(), checked)
        }

    @Test
    fun aPlaceWithNoRoadIsNotChecked() =
        watched {
            state.update { it.copy(route = route.copy(toPlace = Point(1.0, 1.0))) }
            type("ABC1D23")

            assertEquals(emptyList<Pair<String, Long>>(), checked)
        }

    @Test
    fun withNoRulesToBeHadNothingIsSaid() =
        watched {
            file = null
            type("ABC1D23")

            assertNull(state.value.plateNotice)
        }

    @Test
    fun whatTheRulesCoverIsToldAndSoIsAFileThatCannotBeRead() =
        watched {
            type("ABC1D23")
            assertEquals(listOf("Test zone"), state.value.plateCoverage?.zones)

            file = null
            type("ABC1D24")
            assertEquals(PlateCoverage(null), state.value.plateCoverage)
        }
}
