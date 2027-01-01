package app.drawnway

import app.drawnway.core.Point
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

private const val NAME = "Recorded drive"

@OptIn(ExperimentalCoroutinesApi::class)
class DrivenRoutesTest {
    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)
    private val state = MutableStateFlow(UiState())
    private val kept = mutableListOf<String?>()
    private val completed = mutableListOf<Drawing>()
    private val opened = mutableListOf<String>()
    private val app = CoroutineScope(dispatcher + Job())
    private val drafted = mutableListOf<Drawing>()
    private var parts = emptyList<List<Point>>()
    private var soFar = emptyList<List<Point>>()
    private var trip = 1

    @get:Rule
    val folder = TemporaryFolder()

    private val drafts by lazy {
        DrawingDrafts(
            File(folder.root, "draft"),
            DriveDispatchers(dispatcher, dispatcher, dispatcher, dispatcher),
            encode = {
                drafted += it
                byteArrayOf(1)
            },
            decode = { drafted.last() },
        )
    }

    private val routes by lazy {
        DrivenRoutes(
            state,
            DrivenScopes(app, scope, dispatcher, dispatcher),
            DrivenCore({ byteArrayOf(1) }, { parts }, { soFar.ifEmpty { parts } }),
            keep = { _, name -> "id".also { kept.add(name) } },
            open = { opened += it },
            complete = { completed += it },
            drafts = drafts,
            trip = { trip },
        )
    }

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
        assertEquals(listOf("id"), opened)
    }

    @Test
    fun `one with a stretch nobody saw is opened to be completed, and not kept as it is`() {
        parts = listOf(listOf(Point(0.0, 0.0), Point(0.0, 0.01)))
        ended(DrivenWay.None)
        scope.runCurrent()

        assertEquals(listOf(parts.single()), completed.map { it.trace.line() })
        assertEquals(NAME, completed.single().name)
        assertEquals(0, kept.size)
    }

    @Test
    fun `one in more pieces than the core offers is not thrown away`() {
        soFar = List(40) { listOf(Point(0.1 * it, 0.0), Point(0.1 * it, 0.005), Point(0.1 * it, 0.01)) }
        ended(DrivenWay.None)
        scope.runCurrent()

        assertEquals(NAME, completed.single().name)
        assertEquals(true, completed.single().incomplete)
        // Each piece is in it, as it was driven.
        val drawn =
            completed
                .single()
                .trace.legs
                .filterIsInstance<DrawnLeg.ByHand>()
        assertEquals(soFar, drawn.map { it.line })
        assertEquals(null, state.value.problem)
    }

    @Test
    fun `a piece that goes on from the one before has no road between them`() {
        val (here, there, beyond) = List(3) { Point(0.0, 0.01 * it) }
        val drawing = drawingOfParts(listOf(listOf(here, there), listOf(there, beyond)))

        assertEquals(listOf(listOf(here, there), listOf(there, beyond)), drawing.trace.legs.map { (it as DrawnLeg.ByHand).line })
    }

    @Test
    fun `one that hardly moved has nothing to keep`() {
        soFar = listOf(listOf(Point(0.0, 0.0), Point(0.0, 0.0002)))
        ended(DrivenWay.None)
        scope.runCurrent()

        assertEquals(0, completed.size)
        assertEquals(Problem.NothingRecorded, state.value.problem)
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

    @Test
    fun `a drive that ends because the app is closed is kept`() {
        ended(DrivenWay.Offered)
        app.cancel()
        scope.runCurrent()

        assertEquals(listOf<String?>(NAME), kept)
    }

    @Test
    fun `a drive under way is kept from time to time, until it ends`() {
        parts = listOf(listOf(Point(0.0, 0.0), Point(0.0, 0.01)))
        state.value = UiState(phase = Phase.Driving)
        routes.recording(NAME)
        scope.advanceTimeBy(61_000)
        assertEquals(listOf(NAME), drafted.map { it.name })

        state.value = UiState()
        scope.advanceUntilIdle()
        assertEquals(1, drafted.size)
    }
}
