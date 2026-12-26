package app.drawnway

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class HintsTest {
    private val route = LoadedRoute(name = "Loop", lengthMeters = 1_200.0, turns = 3, line = emptyList())
    private val saved = SavedRoute(id = "a", name = "Loop", lengthMeters = 1_200.0, turns = 3, addedAtMillis = 0)

    private fun seen(vararg hints: Hint) =
        Preferences(hintsSeen = hints.toSet() + Hint.Guide + Hint.Details + Hint.PressMap, floatingWindow = true)

    @Test
    fun aTipIsShownWhereItsSubjectIsAtHandAndOnlyUntilSeen() {
        // An empty list has no route whose options could be opened.
        assertNull(UiState(preferences = seen()).hint())
        val listed = UiState(saved = listOf(saved), preferences = seen())
        assertEquals(Hint.RouteOptions, listed.hint())
        assertNull(listed.copy(preferences = seen(Hint.RouteOptions)).hint())

        val ready = UiState(phase = Phase.Ready, route = route, preferences = seen())
        assertEquals(Hint.BannerTouch, ready.hint())
        assertEquals(Hint.SmallWindow, ready.copy(preferences = seen(Hint.BannerTouch)).hint())
        assertNull(ready.copy(preferences = seen(Hint.BannerTouch, Hint.SmallWindow)).hint())
    }

    @Test
    fun theGuideIsToldOfFirstAndTheDetailsWithARoute() {
        assertEquals(Hint.Guide, UiState().hint())
        val ready = UiState(phase = Phase.Ready, route = route)
        assertEquals(Hint.Details, ready.hint())
        assertEquals(Hint.PressMap, ready.copy(preferences = Preferences(hintsSeen = setOf(Hint.Details))).hint())
        // With no line to follow there are no details, nor a line to leave a note on.
        assertNull(ready.copy(route = route.copy(toPlace = Point(48.0, 2.0))).hint())
    }

    @Test
    fun noTipIsShownOnATripNorWhenTheyAreTurnedOffNorOverAProblem() {
        for (phase in listOf(Phase.Driving, Phase.Loading, Phase.Arrived)) {
            assertNull(phase.name, UiState(phase = phase, route = route, saved = listOf(saved)).hint())
        }
        val ready = UiState(phase = Phase.Ready, route = route)
        assertNull(ready.copy(preferences = Preferences(hints = false)).hint())
        assertNull(ready.copy(problem = Problem.Other).hint())
    }

    @Test
    fun noTipIsShownOverWhatTheFirstScreenOffers() {
        val monday = LocalDate.of(2026, 12, 21).atTime(8, 0)
        val trips = (1L..5L).map { startedAt(TripTarget.Route("a", reversed = false), monday.minusDays(7 - it % 5)) }
        val usual = UiState(saved = listOf(saved), tripStarts = trips)
        assertNull(usual.hint(monday))
        assertEquals(Hint.Guide, usual.hint(monday.plusHours(6)))
        assertNull(UiState(parked = Point(48.0, 2.0)).hint())
        assertEquals(2, usual.copy(parked = Point(48.0, 2.0)).offers(monday))
        // One refused for the day, or of a route deleted since, is not on the screen.
        assertEquals(0, usual.copy(usualRefused = monday.toLocalDate()).offers(monday))
        assertEquals(1, usual.copy(usualRefused = monday.toLocalDate().minusDays(1)).offers(monday))
        assertEquals(0, usual.copy(saved = emptyList()).offers(monday))
        assertEquals(0, UiState(resumable = TripMarker("gone", reversed = false, startedAtMillis = 0)).offers(monday))
        // The offers are of the first screen: a route that is open keeps its tips.
        assertEquals(Hint.Details, UiState(phase = Phase.Ready, route = route, parked = Point(48.0, 2.0)).hint())
    }

    @Test
    fun aTipAboutSomethingThatIsNotThereIsLeftForLater() {
        // Straight to a place there is no turn to hear again, and the window is there only for who asked for it.
        val toPlace =
            UiState(phase = Phase.Ready, route = route.copy(toPlace = Point(48.0, 2.0)), preferences = Preferences(floatingWindow = true))
        assertEquals(Hint.SmallWindow, toPlace.hint())
        assertNull(toPlace.copy(preferences = Preferences()).hint())
        // Nor is a window promised on a device that has none.
        assertNull(toPlace.copy(smallWindows = false).hint())
    }

    @Test
    fun theTipsSeenSurviveBeingStoredAndUnknownNamesAreLeftOut() {
        val seen = setOf(Hint.SmallWindow, Hint.RouteOptions)
        assertEquals(seen, hintsOf(seen.stored()))
        assertEquals(setOf(Hint.BannerTouch), hintsOf("BannerTouch,FromALaterVersion,"))
        assertEquals(emptySet<Hint>(), hintsOf(""))
    }
}
