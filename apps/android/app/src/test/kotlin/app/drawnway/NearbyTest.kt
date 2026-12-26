package app.drawnway

import app.drawnway.core.NearbyKind
import app.drawnway.core.NearbyPlace
import app.drawnway.core.ParkingKind
import app.drawnway.core.Point
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

private const val DAY_MS = 24L * 60 * 60 * 1000

@OptIn(ExperimentalCoroutinesApi::class)
class NearbyTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)
    private val end = Point(48.85837, 2.29448)
    private val route =
        LoadedRoute(name = null, lengthMeters = 30_000.0, turns = 2, line = listOf(end, end), id = "a", calculated = true)
    private val state = MutableStateFlow(UiState(phase = Phase.Ready, route = route))
    private val fuel = place("Fuel")
    private val garage = place("Garage")
    private val sent = mutableListOf<String>()
    private val around = mutableListOf<Point?>()
    private val searched = mutableListOf<Point>()
    private var answer: CompletableDeferred<ByteArray?> = CompletableDeferred("yes".encodeToByteArray())
    private var readable = true
    private var now = System.currentTimeMillis()
    private var left: Double? = null

    private fun place(name: String?) = NearbyPlace(name, NearbyKind.FUEL, end, 100.0, 20.0, null, null, null)

    private fun nearby(folder: File) =
        Nearby(
            state,
            scope,
            dispatcher,
            NearbyOutside(
                ask = { query ->
                    sent += query
                    answer.await()
                },
                remaining = { left },
                parking = {
                    searched += it
                    "searched".encodeToByteArray()
                },
            ),
            NearbyCore(
                query = {
                    around += it.destination
                    "${it.target}@${it.fromM.toInt()}"
                },
                read = { bytes, _ -> listOf(if (bytes.decodeToString() == "searched") garage else fuel).takeIf { readable } },
                covers = { asked, from, _ -> from - asked <= 10_000 },
            ),
            folder,
            wallClock = { now },
        )

    private fun Nearby.take(target: NearbyTarget): NearbyState {
        pick(target)
        scope.advanceUntilIdle()
        return state.value.nearby
    }

    @Test
    fun `an answer is kept for the route and not asked for again`() {
        val folder = temporary.newFolder()
        assertEquals(listOf(fuel), nearby(folder).take(NearbyTarget.Fuel).places)
        assertEquals(listOf(fuel), nearby(folder).take(NearbyTarget.Fuel).places)
        assertEquals(listOf("Fuel@0"), sent)
        nearby(folder).take(NearbyTarget.Food)
        assertEquals(listOf("Fuel@0", "Food@0"), sent)
    }

    @Test
    fun `an answer a week old or far behind the driver is asked for again`() {
        val folder = temporary.newFolder()
        nearby(folder).take(NearbyTarget.Fuel)
        state.value = state.value.copy(phase = Phase.Driving)
        left = 15_000.0
        nearby(folder).take(NearbyTarget.Fuel)
        now += 8 * DAY_MS
        nearby(folder).take(NearbyTarget.Fuel)
        assertEquals(listOf("Fuel@0", "Fuel@15000", "Fuel@15000"), sent)
    }

    @Test
    fun `parking is looked for where the route leads and along a line that leads nowhere in particular`() {
        assertEquals(NearbyTarget.Destination, nearby(temporary.newFolder()).take(NearbyTarget.Parking).target)
        state.value = state.value.copy(route = route.copy(calculated = false))
        assertEquals(NearbyTarget.Parking, nearby(temporary.newFolder()).take(NearbyTarget.Parking).target)
    }

    @Test
    fun `the car parks are listed once the chosen route is open and not when it did not open`() {
        for ((phase, target) in listOf(Phase.Ready to NearbyTarget.Destination, Phase.Idle to null)) {
            state.value = UiState(phase = Phase.Loading)
            nearby(temporary.newFolder()).parkOnceOpen()
            scope.advanceUntilIdle()
            assertEquals(null, state.value.nearby.target)
            state.value = UiState(phase = phase, route = route)
            scope.advanceUntilIdle()
            assertEquals(target, state.value.nearby.target)
        }
    }

    @Test
    fun `a list put away while the route opens does not come back`() {
        state.value = UiState(phase = Phase.Loading)
        val nearby = nearby(temporary.newFolder())
        nearby.parkOnceOpen()
        scope.advanceUntilIdle()
        nearby.close()
        state.value = UiState(phase = Phase.Ready, route = route)
        scope.advanceUntilIdle()
        assertEquals(null, state.value.nearby.target)
    }

    @Test
    fun `another car park is looked for around the place and not around the one chosen`() {
        val place = Point(48.86, 2.3)
        val plan = RoadPlan(destination = PlacePin(end), hunt = ParkingHunt(PlacePin(place), emptyList()))
        state.value = state.value.copy(plan = plan)
        nearby(temporary.newFolder()).take(NearbyTarget.Destination)
        assertEquals(listOf(place), around)
    }

    @Test
    fun `no second request goes out while one is on its way`() {
        answer = CompletableDeferred()
        val nearby = nearby(temporary.newFolder())
        assertTrue(nearby.take(NearbyTarget.Fuel).asking)
        nearby.take(NearbyTarget.Fuel)
        assertEquals(1, sent.size)
        answer.complete("yes".encodeToByteArray())
        scope.advanceUntilIdle()
        assertEquals(listOf(fuel), state.value.nearby.places)
    }

    @Test
    fun `a failure keeps nothing`() {
        val folder = temporary.newFolder()
        readable = false
        assertTrue(nearby(folder).take(NearbyTarget.Fuel).failed)
        answer = CompletableDeferred(null as ByteArray?)
        assertTrue(nearby(folder).take(NearbyTarget.Fuel).failed)
        assertEquals(0, folder.listFiles().orEmpty().size)
        assertEquals(2, sent.size)
    }

    @Test
    fun `car parks no map service told come from the place search and are not kept`() {
        val folder = temporary.newFolder()
        answer = CompletableDeferred(null as ByteArray?)
        assertEquals(listOf(garage), nearby(folder).take(NearbyTarget.Destination).places)
        assertEquals(listOf(end), searched)

        // The map service is back: its list is the whole one.
        answer = CompletableDeferred("yes".encodeToByteArray())
        assertEquals(listOf(fuel), nearby(folder).take(NearbyTarget.Destination).places)
        assertEquals(1, searched.size)

        // The place search is not asked for anything else.
        answer = CompletableDeferred(null as ByteArray?)
        assertTrue(nearby(folder).take(NearbyTarget.Food).failed)
        assertEquals(1, searched.size)
    }

    @Test
    fun `closing drops the list and a place picked stays on the map`() {
        val nearby = nearby(temporary.newFolder())
        nearby.take(NearbyTarget.Destination)
        nearby.focus(fuel)
        assertEquals(fuel, state.value.nearby.focus)
        assertEquals(listOf(fuel), state.value.nearby.places)
        nearby.close()
        assertEquals(NearbyState(), state.value.nearby)
    }

    @Test
    fun `a list of another route is not shown`() {
        nearby(temporary.newFolder()).take(NearbyTarget.Fuel)
        assertEquals(NearbyState(), state.value.nearby.of(route.copy()))
    }

    @Test
    fun `only a road route or a place has a destination`() {
        assertEquals(end, route.destination())
        assertNull(route.copy(calculated = false).destination())
        assertEquals(end, route.copy(calculated = false, line = emptyList(), toPlace = end).destination())
    }

    @Test
    fun `a row says how far off the route, or what parking is like`() {
        val park = place(null).copy(fee = false, parking = ParkingKind.UNDERGROUND, capacity = 80u)
        assertEquals(listOf(NearbyDetail.Off(20.0)), park.details(NearbyTarget.Parking))
        assertEquals(
            listOf(NearbyDetail.Fee(false), NearbyDetail.Built(ParkingKind.UNDERGROUND), NearbyDetail.Capacity(80)),
            park.details(NearbyTarget.Destination),
        )
        assertEquals(emptyList<NearbyDetail>(), place(null).details(NearbyTarget.Destination))
    }
}
