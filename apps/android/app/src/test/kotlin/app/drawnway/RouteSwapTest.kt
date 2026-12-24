package app.drawnway

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteSwapTest {
    private val under = LoadedRoute(name = null, lengthMeters = 900.0, turns = 2, line = emptyList(), id = "a", load = 1uL)
    private val new = under.copy(id = "b", load = 2uL)
    private val state = MutableStateFlow(UiState(route = under, phase = Phase.Driving))
    private val followed = mutableListOf<Pair<LoadedRoute, Boolean>>()
    private val reopened = mutableListOf<RouteSource.Saved>()
    private val dropped = mutableListOf<String>()
    private var whileLoading: () -> Unit = {}

    private val swap =
        RouteSwap(
            state,
            load = {
                whileLoading()
                RouteLoad.Loaded(new, kept = true)
            },
            follow = { route, rerouted -> followed += route to rerouted },
            reopen = { reopened += it },
            close = {},
            drop = { dropped += it },
        )

    @Test
    fun aRouteReadUnderTheTripTakesItsPlace() =
        runTest {
            assertTrue(swap.take(byteArrayOf(), rerouted = true))

            assertEquals(new, state.value.route)
            assertEquals(listOf(new to true), followed)
        }

    @Test
    fun aStopWhileTheRouteIsReadKeepsThePreviewAndHandsItBackToTheCore() =
        runTest {
            whileLoading = { state.update { it.copy(phase = Phase.Ready) } }

            assertFalse(swap.take(byteArrayOf(), rerouted = true))

            assertEquals(under, state.value.route)
            assertTrue(followed.isEmpty())
            assertEquals(listOf(RouteSource.Saved("a", corrected = false)), reopened)
            assertEquals(listOf("b"), dropped)
        }
}
