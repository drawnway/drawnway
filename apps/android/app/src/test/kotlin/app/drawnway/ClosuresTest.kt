package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.ProblemKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private val AHEAD = Point(48.8606, 2.3376)

@OptIn(ExperimentalCoroutinesApi::class)
class ClosuresTest {
    private val scope = TestScope(StandardTestDispatcher())
    private val state = MutableStateFlow(UiState(phase = Phase.Driving))
    private val rerouted = mutableListOf<Int>()
    private val marked = mutableListOf<Double>()
    private var place: Point? = AHEAD
    private var solvedAt = 1
    private val written = mutableListOf<List<Point>>()
    private var answer = WayBackShown()
    private val held = CompletableDeferred<Unit>()
    private var holds = false

    private val closures =
        Closures(
            state,
            scope,
            mark = { further ->
                marked += further
                place
            },
            stopsLeft = { 2 },
            keep = { written += it },
            reroute = { left ->
                rerouted += left
                if (holds) held.await()
                if (rerouted.size >= solvedAt) answer else WayBackShown(problem = WayBackProblem.NoWay)
            },
        )

    private fun tell(calculated: Boolean): UiState {
        state.value =
            state.value.copy(
                route = LoadedRoute(name = null, lengthMeters = 1_000.0, turns = 0, line = emptyList(), calculated = calculated),
            )
        closures.tell()
        scope.runCurrent()
        return state.value
    }

    @Test
    fun `the line of the driver is never replaced, only kept off on the way back`() {
        val told = tell(calculated = false)

        assertEquals(emptyList<Int>(), rerouted)
        assertEquals(Note.ClosureKept, told.note)
        assertEquals(listOf(AHEAD), told.refusedNow().spots().map { it.point })
    }

    @Test
    fun `a calculated route is asked for again through the stops left`() {
        val told = tell(calculated = true)

        assertEquals(listOf(2), rerouted)
        assertEquals(Note.ClosureAround, told.note)
        assertEquals(false, told.closing)
    }

    @Test
    fun `a closure is kept at once and is not of the next trip`() {
        holds = true
        answer = WayBackShown(problem = WayBackProblem.NoWay)
        tell(calculated = true)
        // The system can close the app before the answer comes.
        assertEquals(listOf(listOf(AHEAD)), written)

        state.value = state.value.copy(phase = Phase.Ready, closed = emptyList())
        scope.runCurrent()
        state.value = state.value.copy(phase = Phase.Driving)
        held.complete(Unit)
        scope.runCurrent()

        assertEquals(emptyList<Point>(), state.value.closed)
        assertEquals(listOf(listOf(AHEAD)), written)
        assertEquals(null, state.value.problem)
        assertFalse(state.value.closing)
    }

    @Test
    fun `no way around is said`() {
        answer = WayBackShown(problem = WayBackProblem.NoWay)
        assertEquals(Problem.NoWayAroundClosure, tell(calculated = true).problem)
        assertEquals(listOf(0.0, 100.0, 200.0), marked)
    }

    @Test
    fun `with no road ahead nothing is marked`() {
        place = null
        val told = tell(calculated = true)

        assertEquals(Problem.NothingToClose, told.problem)
        assertEquals(emptyList<Point>(), told.closed)
    }

    @Test
    fun `no more than a few are kept, the newest`() {
        val many = (0..9).fold(UiState()) { now, at -> now.withClosed(Point(at.toDouble(), 0.0)) }.closed

        assertEquals(8, many.size)
        assertEquals(9.0, many.last().lat, 0.0)
        assertEquals(8, closedEntries(many).map { it.id }.toSet().size)
    }

    @Test
    fun `with no way out of the block the place is tried further on`() {
        solvedAt = 2
        val told = tell(calculated = true)

        assertEquals(listOf(0.0, 100.0), marked)
        assertEquals(Note.ClosureAround, told.note)
        assertEquals(1, told.closed.size)
    }

    @Test
    fun `a new route through the closed road is no way around it`() {
        val closed = Entered(ProblemKind.REFUSED_SPOT, refused = closedEntries(listOf(AHEAD)).single().id)
        val avoided = Entered(ProblemKind.REFUSED_SPOT, refused = 1u)

        fun answer(vararg entered: List<Entered>) = PlanAnswer.Routes(emptyList(), emptyList(), emptyList(), entered.toList())

        assertTrue(answer(listOf(avoided, closed)).entersClosure())
        // Only the first is taken, and what is always avoided is told of in another way.
        assertFalse(answer(listOf(avoided), listOf(closed)).entersClosure())
    }

    @Test
    fun `with no way around it the driver is told`() {
        answer = WayBackShown(problem = WayBackProblem.NoWay)

        assertEquals(Problem.NoWayAroundClosure, tell(calculated = true).problem)
    }

    @Test
    fun `a road closed right ahead is kept in the request`() {
        val vehicle = Point(AHEAD.lat - 0.0005, AHEAD.lng)
        val now = UiState().withClosed(AHEAD)

        assertEquals(listOf(AHEAD), now.spotsOff(emptyList(), listOf(vehicle, Point(48.9, 2.4))))
    }

    @Test
    fun `a closed road is written on the trip and read back`() {
        assertEquals(listOf(AHEAD), decodeClosed(encodeClosed(tell(calculated = false).closed)))
        assertEquals(listOf(listOf(AHEAD)), written)
        assertEquals(emptyList<Point>(), decodeClosed(null))
        assertEquals(listOf(AHEAD), decodeClosed("x;95,0;" + encodeTripPlace(AHEAD)))
    }

    @Test
    fun `a road closed in a demo is not written on the trip that waits`() {
        state.value = state.value.copy(demo = true)
        tell(calculated = false)

        assertEquals(emptyList<List<Point>>(), written)
    }

    @Test
    fun `a trip taken up again has its closed roads before its route is asked for`() {
        val trip = TripMarker("a", reversed = false, startedAtMillis = 0, closed = listOf(AHEAD))

        Told(state).takeUp(trip)

        assertEquals(listOf(AHEAD), state.value.closed)
    }
}
