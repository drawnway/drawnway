package app.drawnway

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SpareRoutesTest {
    private val state = MutableStateFlow(UiState(saved = listOf(saved("own")), route = route("own"), phase = Phase.Driving))

    @Test
    fun afterThreeReroutesTheLibraryIsAsItWasBefore() =
        runTest {
            val spares = SpareRoutes(state, backgroundScope, ::drop)
            for (id in listOf("one", "two", "three")) {
                takeUnderTrip(spares, id)
                // Only the one driven is there beside the driver's own.
                assertEquals(listOf("own", id), kept())
            }

            state.update { it.copy(phase = Phase.Ready) }
            runCurrent()
            assertEquals(listOf("own", "three"), kept())

            state.update { it.copy(phase = Phase.Idle, route = null) }
            runCurrent()
            assertEquals(listOf("own"), kept())
        }

    @Test
    fun aRouteTheDriverNamedStays() =
        runTest {
            val spares = SpareRoutes(state, backgroundScope, ::drop)
            takeUnderTrip(spares, "one")

            state.update { it.copy(saved = listOf(saved("own"), saved("one").copy(name = "To the lake"))) }
            state.update { it.copy(phase = Phase.Idle, route = null) }
            runCurrent()

            assertEquals(listOf("own", "one"), kept())
        }

    @Test
    fun aRouteThatCameWithNoNameStaysOnceTheDriverNamesItOnTheTrip() =
        runTest {
            val spares = SpareRoutes(state, backgroundScope, ::drop)
            state.update { it.copy(saved = it.saved + saved("one").copy(name = null), route = route("one")) }
            spares.add("one")
            runCurrent()

            state.update { it.copy(saved = listOf(saved("own"), saved("one").copy(name = "To the lake"))) }
            runCurrent()
            state.update { it.copy(phase = Phase.Idle, route = null) }
            runCurrent()

            assertEquals(listOf("own", "one"), kept())
        }

    @Test
    fun aRoutePutAsideToLookForAStopStays() =
        runTest {
            val spares = SpareRoutes(state, backgroundScope, ::drop)
            takeUnderTrip(spares, "one")

            state.update { it.copy(phase = Phase.Idle, route = null, plan = RoadPlan(asideId = "one")) }
            runCurrent()

            assertEquals(listOf("own", "one"), kept())
        }

    @Test
    fun aRouteTheDriverMadeTheirsStaysAfterTheTrip() =
        runTest {
            val spares = SpareRoutes(state, backgroundScope, ::drop)
            state.update { it.copy(saved = it.saved + saved("one").copy(spare = true), route = route("one")) }
            spares.add("one")
            runCurrent()

            state.update { now -> now.copy(saved = now.saved.map { it.copy(spare = false) }) }
            state.update { it.copy(phase = Phase.Idle, route = null) }
            runCurrent()

            assertEquals(listOf("own", "one"), kept())
        }

    private fun TestScope.takeUnderTrip(
        spares: SpareRoutes,
        id: String,
    ) {
        state.update { it.copy(saved = it.saved + saved(id), route = route(id)) }
        spares.add(id)
        runCurrent()
    }

    private fun kept() = state.value.saved.map { it.id }

    private fun drop(id: String) = state.update { now -> now.copy(saved = now.saved.filterNot { it.id == id }) }

    private fun saved(id: String) = SavedRoute(id, "Route $id", lengthMeters = 900.0, turns = 2, addedAtMillis = 0)

    private fun route(id: String) = LoadedRoute(name = "Test", lengthMeters = 900.0, turns = 2, line = emptyList(), id = id)
}
