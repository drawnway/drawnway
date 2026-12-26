package app.drawnway

import app.drawnway.core.Point
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchHistoryTest {
    private val door = Point(0.0, 0.0)
    private val route = LoadedRoute(name = "Clinic", lengthMeters = 900.0, turns = 2, line = listOf(Point(0.0, 0.1), door))

    private fun saved(
        id: String,
        name: String? = "Clinic",
    ) = SavedRoute(id, name, lengthMeters = 900.0, turns = 2, addedAtMillis = 0)

    @Test
    fun onlyTheNumberOfASecondRouteIsPutAside() {
        assertTrue(isNumbered("Clinic", "clinic"))
        assertTrue(isNumbered("Clinic", "Clinic (12)"))
        assertFalse(isNumbered("Clinic", "Clinic (night)"))
        val long = "n".repeat(120)
        assertTrue(isNumbered(long, uniqueName(long, listOf(long)).orEmpty()))
        assertFalse(isNumbered("Clinic", "Clinic North"))
        assertFalse(isNumbered("Clinic", "Old Clinic"))
    }

    @Test
    fun aNewSearchReplacesTheEarlierOnesForThatPlaceAndNothingTheDriverKept() =
        runTest {
            val list =
                listOf(
                    saved("first"),
                    saved("second", "Clinic (2)"),
                    saved("renamed", "Clinic at night"),
                    saved("numbered by the driver", "Clinic (7)").copy(renamed = true),
                    saved("unnamed", null),
                    saved("folder").copy(folder = InFolder("Trips")),
                    saved("stops").copy(stops = 1),
                    saved("planned"),
                    // Drawn, brought in, or with notes: the reading of the file gives no end.
                    saved("drawn"),
                    saved("elsewhere"),
                )
            val ends = list.associate { it.id to door } - "drawn" + ("elsewhere" to Point(0.0, 0.01)) + ("second" to Point(0.0, 0.002))

            assertEquals(listOf("first", "second"), list.earlierSearches(route, setOf("planned"), ends::get).map { it.id })
            assertEquals(emptyList<SavedRoute>(), list.earlierSearches(route.copy(name = null), emptySet(), ends::get))
        }

    @Test
    fun aRouteSomethingLeadsToIsSettled() {
        val plan = PlannedDrive("p", "Clinic", 0, false, 0, door, "planned")
        val state = UiState(mapRoute = "map", route = route.copy(id = "open"))
        assertEquals(setOf("planned", "pinned", "map", "open"), state.settledRoutes(listOf(plan), setOf("pinned")))
    }
}
