package app.drawnway

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

class RouteTitleTest {
    private val corner = Point(-1.0, 2.0)
    private val route =
        LoadedRoute(placeText(corner), 900.0, 2, listOf(Point(0.0, 0.1), corner), calculated = true, endStreet = "Long Street")

    @Test
    fun onlyARouteCalledByCoordinatesIsToldByItsStreet() {
        assertEquals("Long Street", route.title)
        assertEquals("Long Street", route.copy(name = placeText(corner) + " (2)").title)
        assertEquals("Museum", route.copy(name = "Museum").title)
        assertEquals("12, 14", route.copy(name = "12, 14").title)
        assertNull(route.copy(name = null).title)
        assertEquals(placeText(corner), route.copy(endStreet = null).title)
    }

    @Test
    fun aSavedRouteKeepsItsStreetAndANameTheDriverGaveWins() {
        val entry = route.entry("id", route.name, 0, emptyList(), null)
        assertEquals(entry, parseEntry(entry.line()))
        assertEquals("Long Street", entry.title)
        // Of its corrected version, whose file tells no street.
        assertEquals("Long Street", route.copy(endStreet = null).named(entry).title)
        val renamed = entry.copy(renamed = true)
        assertEquals(route.name, renamed.title)
        assertEquals(route.name, route.named(renamed).title)
        // As written before the street was kept.
        assertNull(parseEntry(entry.line().substringBeforeLast('\t'))?.endStreet)
    }

    @Test
    fun aTripToAPlaceWithNoNameIsLearnedWithItsStreet() {
        val target = route.target() as TripTarget.Place
        assertEquals("Long Street", target.pin.title)
        assertEquals(route.name, target.pin.name)
        val starts = List(5) { startedAt(target, LocalDateTime.of(2026, 1, 5 + it, 8, 0)) }
        assertEquals(starts, decodeStarts(encodeStarts(starts)))
        assertEquals(
            "Long Street",
            starts
                .frequentPlaces(emptyList())
                .single()
                .place.title,
        )
    }

    @Test
    fun aRecentPlaceWithNoNameIsToldByItsStreetAndStaysThatPlace() {
        val state = UiState(route = route, plan = RoadPlan(destination = PlacePin(corner)))
        val gone = state.placeGoneTo(route)
        assertEquals(PlacePin(corner, street = "Long Street"), gone)
        assertEquals(listOf(gone), decodeRecent(encodeRecent(listOfNotNull(gone))))
        assertEquals("Long Street", gone?.title)
        assertEquals(placeText(corner), gone?.let { RoadPlan().nameTo(it) })
        // Gone to again with no road known: the street stays.
        val straight = routeTo(PlacePin(corner, street = "Long Street"))
        assertEquals("Long Street", straight.title)
        assertEquals(gone, UiState(route = straight).placeGoneTo(straight))
        // A name that is the same as the street is a name.
        val same = PlacePin(corner, "Long Street")
        assertEquals(listOf(same), decodeRecent(encodeRecent(listOf(same.withStreet("Long Street")))))
        val named = state.copy(plan = RoadPlan(destination = PlacePin(corner, "Museum")))
        assertEquals(PlacePin(corner, "Museum"), named.placeGoneTo(route))
    }
}
