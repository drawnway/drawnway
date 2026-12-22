package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.RestrictedZone
import app.drawnway.core.Restrictions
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
    private var file: ByteArray? = byteArrayOf(1)
    private var now = 1_000L

    private val warnings =
        PlateWarnings(
            state,
            rules = {
                fetched++
                file
            },
            check = { _, plate, at ->
                checked += plate to at
                Restrictions(listOf(RestrictedZone("xx", "Test zone", 0.0, 420u, 600u, 0L, false)), emptyList(), null)
            },
            wallClock = { now },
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
}
