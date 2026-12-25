package app.drawnway

import app.drawnway.core.OpenState
import app.drawnway.core.Opening
import app.drawnway.core.Point
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class PlaceHoursTest {
    private val museum = PlacePin(Point(-23.5614, -46.6559), "Museum")
    private val door = Point(-23.5612, -46.6557)

    /** Open until six in the evening. */
    private val read: ReadHours = { _, at ->
        Opening(if (at.minute.toInt() < 18 * 60) OpenState.OPEN else OpenState.CLOSED, null)
    }

    @Test
    fun aPlaceThatClosesBeforeTheArrivalWarns() {
        val halfPastFive = Instant.parse("2026-12-21T17:30:00Z").toEpochMilli()
        val closed = { hours: String?, minutes: Int -> closedOnArrival(hours, minutes * 60.0, halfPastFive, ZoneOffset.UTC, read) }

        assertTrue(closed("hours", 40))
        assertFalse(closed("hours", 20))
        assertFalse(closed(null, 40))
        // The service gave no time to drive.
        assertFalse(closed("hours", 0))
    }

    @Test
    fun hoursAreAskedOncePerPlaceAndNeverShownForAnother() =
        runTest {
            val asked = mutableListOf<PlacePin>()
            val state = MutableStateFlow(UiState(preferences = Preferences(onlineLookups = true)))
            backgroundScope.launch {
                followPlaceHours(state) {
                    asked += it
                    PlaceHours(it, "24/7", listOf(door))
                }
            }

            state.update { it.copy(place = museum) }
            runCurrent()
            assertEquals("24/7", state.value.hoursOf(museum))

            // The same place, now where the routes on offer go.
            state.update { it.copy(place = null, plan = RoadPlan(destination = museum)) }
            runCurrent()
            assertEquals(listOf(museum), asked)
            assertEquals(listOf(door), state.value.doorsAtTheEnd())
            state.update { it.copy(plan = RoadPlan(destination = museum.copy(point = door))) }
            assertEquals(emptyList<Point>(), state.value.doorsAtTheEnd())
            assertNull(state.value.hoursOf(museum.copy(name = "Theatre")))
        }

    @Test
    fun aRoadRouteOpenedAgainTellsTheHoursOfThePlaceItEndsAt() =
        runTest {
            val line = listOf(Point(0.0, 0.0), museum.point)
            val route = LoadedRoute(name = museum.name, lengthMeters = 1_000.0, turns = 0, line = line, calculated = true)
            val state = MutableStateFlow(UiState(route = route, preferences = Preferences(onlineLookups = true)))
            backgroundScope.launch { followPlaceHours(state) { PlaceHours(it, "24/7") } }
            runCurrent()

            assertEquals("24/7", state.value.hoursAtTheEnd())
            // A line the driver brought in ends anywhere: its name is not that of a place.
            state.value = UiState(route = route.copy(calculated = false), preferences = Preferences(onlineLookups = true))
            runCurrent()
            assertNull(state.value.hoursAtTheEnd())
        }

    @Test
    fun nothingIsAskedWithLookupsOffOrForASpotWithNoName() =
        runTest {
            val asked = mutableListOf<PlacePin>()
            val state = MutableStateFlow(UiState(place = museum, preferences = Preferences(onlineLookups = false)))
            backgroundScope.launch {
                followPlaceHours(state) {
                    asked += it
                    null
                }
            }
            runCurrent()
            state.value = UiState(place = museum.copy(name = null), preferences = Preferences(onlineLookups = true))
            runCurrent()

            assertEquals(emptyList<PlacePin>(), asked)
        }
}
