package app.drawnway

import app.drawnway.core.Point
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

// Public places of Avenida Paulista.
private val MUSEUM = PlacePin(Point(-23.5614, -46.6559), "Museum")
private val MALL = PlacePin(Point(-23.5702, -46.6446), "Mall")
private val GATE = Point(-23.5611, -46.6552)

@OptIn(ExperimentalCoroutinesApi::class)
class ArrivalsTest {
    private val state = MutableStateFlow(UiState(preferences = Preferences(onlineLookups = true)))
    private val asked = mutableListOf<Point>()
    private val arrivals =
        Arrivals(state) {
            asked += it
            Entrance(GATE.takeIf { _ -> it == MUSEUM.point })
        }

    private fun driving(
        to: PlacePin,
        line: List<Point>,
    ) = state.value.copy(
        phase = Phase.Driving,
        route = LoadedRoute(name = "Way", lengthMeters = 900.0, turns = 1, line = line, calculated = true),
        plan = RoadPlan(destination = to),
    )

    @Test
    fun `a route goes to the entrance of a place and to the place itself where none is known`() =
        runTest {
            assertEquals(listOf(GATE), arrivals.of(RoadPlan(destination = MUSEUM)))
            assertEquals(listOf(GATE, MALL.point), arrivals.of(RoadPlan(stops = listOf(MUSEUM), destination = MALL)))
        }

    @Test
    fun `the entrance is learned while the place is looked at and asked for once`() =
        runTest {
            backgroundScope.launch { arrivals.follow() }
            state.update { it.copy(place = MUSEUM) }
            runCurrent()
            assertEquals(listOf(MUSEUM.point), asked)

            arrivals.of(RoadPlan(destination = MUSEUM))
            assertEquals(1, asked.size)
        }

    @Test
    fun `a point on the map an unsure one and a driver who allows no lookups are not asked about`() =
        runTest {
            val pressed = MUSEUM.copy(name = null)
            assertEquals(listOf(MUSEUM.point), arrivals.of(RoadPlan(destination = pressed)))
            arrivals.of(RoadPlan(destination = MUSEUM.copy(approximate = true)))
            state.update { it.copy(preferences = Preferences(onlineLookups = false)) }
            arrivals.of(RoadPlan(destination = MUSEUM))
            assertEquals(emptyList<Point>(), asked)
        }

    @Test
    fun `a point pressed where a known place stands is still that point`() =
        runTest {
            arrivals.of(RoadPlan(destination = MUSEUM))
            for (point in listOf(MUSEUM.copy(name = null), MUSEUM.copy(approximate = true))) {
                assertEquals(listOf(MUSEUM.point), arrivals.of(RoadPlan(destination = point)))
                assertEquals(listOf(MUSEUM.point, MALL.point), arrivals.of(RoadPlan(stops = listOf(point), destination = MALL)))
            }
        }

    @Test
    fun `a stop of the trip keeps its entrance however many places are looked at`() =
        runTest {
            val plan = RoadPlan(stops = listOf(MUSEUM), destination = MALL)
            arrivals.of(RoadPlan(destination = MUSEUM))
            state.update { it.copy(plan = plan) }
            repeat(100) { arrivals.of(RoadPlan(destination = PlacePin(Point(1.0, it.toDouble()), "Place"))) }
            assertEquals(listOf(GATE, MALL.point), arrivals.of(plan))
        }

    @Test
    fun `a service that does not answer holds the route only for a moment`() =
        runTest {
            val slow = Arrivals(state) { awaitCancellation() }
            assertEquals(listOf(MUSEUM.point), slow.of(RoadPlan(destination = MUSEUM)))
            assertEquals(3_500L, testScheduler.currentTime)

            // The ones asked for beside it end in the same place, and wait no more.
            slow.of(RoadPlan(destination = MUSEUM))
            assertEquals(3_500L, testScheduler.currentTime)
        }

    @Test
    fun `a place looked at again after a failure is asked about again`() =
        runTest {
            var answer: Entrance? = null
            val later = Arrivals(state) { answer }
            backgroundScope.launch { later.follow() }
            state.update { it.copy(place = MUSEUM) }
            runCurrent()
            assertEquals(listOf(MUSEUM.point), later.of(RoadPlan(destination = MUSEUM)))

            answer = Entrance(GATE)
            state.update { it.copy(place = null) }
            runCurrent()
            state.update { it.copy(place = MUSEUM) }
            runCurrent()
            assertEquals(listOf(GATE), later.of(RoadPlan(destination = MUSEUM)))
        }

    @Test
    fun `a route wanted anew after a failure asks about the place again`() =
        runTest {
            var answer: Entrance? = null
            val later = Arrivals(state) { answer }
            assertEquals(listOf(MUSEUM.point), later.of(RoadPlan(destination = MUSEUM)))

            answer = Entrance(GATE)
            assertEquals(listOf(MUSEUM.point), later.of(RoadPlan(destination = MUSEUM)))
            later.startOver()
            assertEquals(listOf(GATE), later.of(RoadPlan(destination = MUSEUM)))
        }

    @Test
    fun `under way a new route ends where the one before did with nothing asked`() =
        runTest {
            state.value = driving(MUSEUM, listOf(MALL.point, GATE))
            assertEquals(listOf(GATE), arrivals.of(RoadPlan(destination = MUSEUM)))
            assertEquals(emptyList<Point>(), asked)

            // A car park picked on the way is somewhere else.
            arrivals.of(RoadPlan(destination = MALL))
            assertEquals(listOf(MALL.point), asked)
        }
}
