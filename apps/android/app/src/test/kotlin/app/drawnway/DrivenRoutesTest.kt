package app.drawnway

import app.drawnway.core.Point
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Test

private const val NAME = "Recorded drive"

@OptIn(ExperimentalCoroutinesApi::class)
class DrivenRoutesTest {
    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)
    private val state = MutableStateFlow(UiState())
    private val kept = mutableListOf<String?>()
    private val completed = mutableListOf<List<List<Point>>>()
    private var parts = emptyList<List<Point>>()
    private var trip = 1

    private val routes =
        DrivenRoutes(
            state,
            scope,
            dispatcher,
            dispatcher,
            DrivenCore({ byteArrayOf(1) }, { parts }),
            keep = { _, name -> kept.add(name) },
            open = {},
            complete = { _, seen -> completed += seen },
            trip = { trip },
        )

    private fun ended(offered: DrivenWay) {
        state.value = UiState(driven = offered)
        routes.recorded(NAME)
    }

    @Test
    fun `a recorded drive is kept with no tap`() {
        ended(DrivenWay.Offered)
        scope.runCurrent()

        assertEquals(listOf<String?>(NAME), kept)
        assertEquals(DrivenWay.Kept, state.value.driven)
    }

    @Test
    fun `one with a stretch nobody saw is opened to be completed, and not kept as it is`() {
        parts = listOf(listOf(Point(0.0, 0.0), Point(0.0, 0.01)))
        ended(DrivenWay.None)
        scope.runCurrent()

        assertEquals(listOf(parts), completed)
        assertEquals(0, kept.size)
    }

    @Test
    fun `one with nothing to keep says so`() {
        ended(DrivenWay.None)
        scope.runCurrent()

        assertEquals(Problem.NothingRecorded, state.value.problem)
    }

    @Test
    fun `the next trip is not disturbed by the end of the last`() {
        parts = listOf(listOf(Point(0.0, 0.0), Point(0.0, 0.01)))
        ended(DrivenWay.None)
        trip = 2
        state.value = UiState(phase = Phase.Driving)
        scope.runCurrent()

        assertEquals(0, completed.size)
        assertEquals(UiState(phase = Phase.Driving), state.value)
    }
}
