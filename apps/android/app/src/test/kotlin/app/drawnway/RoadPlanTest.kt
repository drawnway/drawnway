package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.RoadChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun pin(name: String) = PlacePin(Point(name.length.toDouble(), 0.0), name)

private fun choice(lng: Double) = RoadChoice(ByteArray(0), listOf(Point(0.0, 0.0), Point(0.0, lng)), 60.0, 100.0, false, false, emptyList())

class RoadPlanTest {
    private val stops = listOf(pin("a"), pin("bb"), pin("ccc"))

    @Test
    fun stopsAreLimited() {
        val full = List(MAX_STOPS) { pin("stop $it") }

        assertNull(stopsWith(full, pin("one more")))
        assertEquals(MAX_STOPS, stopsWith(full.drop(1), pin("last"))?.size)
    }

    @Test
    fun aStopFoundOnTheWayComesBeforeThoseStillAheadAndNotThoseMade() {
        assertEquals(listOf(pin("fuel"), stops[2]), stopsAfterNew(stops, pin("fuel"), left = 1))
        assertEquals(listOf(pin("fuel")), stopsAfterNew(stops, pin("fuel"), left = 0))
        assertNull(stopsAfterNew(List(MAX_STOPS) { pin("stop $it") }, pin("fuel"), left = MAX_STOPS))
    }

    @Test
    fun aStopMovesOnePlaceAndNeverOffTheList() {
        assertEquals(listOf(stops[1], stops[0], stops[2]), movedStop(stops, 1, -1))
        assertEquals(listOf(stops[0], stops[2], stops[1]), movedStop(stops, 1, 1))
        assertNull(movedStop(stops, 0, -1))
        assertNull(movedStop(stops, 2, 1))
        assertNull(movedStop(stops, 5, -1))
    }

    @Test
    fun aStopIsRemovedByItsPlace() {
        assertEquals(listOf(stops[0], stops[2]), withoutStop(stops, 1))
        assertNull(withoutStop(stops, 3))
    }

    @Test
    fun skippingLeavesTheStopsAfterTheNextOne() {
        assertEquals(stops.drop(1), stopsAfterSkip(stops, 3))
        assertEquals(listOf(stops[2]), stopsAfterSkip(stops, 2))
        assertEquals(emptyList<PlacePin>(), stopsAfterSkip(stops, 1))
        assertEquals(emptyList<PlacePin>(), stopsAfterSkip(stops, 0))
    }

    @Test
    fun onlyARouteOfTheAnswerCanBeSelected() {
        val plan = RoadPlan(choices = listOf(choice(1.0), choice(2.0)), choosing = true)

        assertEquals(1, plan.selecting(1).selected)
        assertEquals(0, plan.selecting(2).selected)
        assertEquals(listOf(plan.choices[0].line), plan.selecting(1).otherLines())
    }

    @Test
    fun stopsAreOfferedOnlyToARoutePreviewedOrPutAside() {
        val plan = RoadPlan(destination = pin("end"))

        assertFalse(plan.takesStops)
        assertTrue(plan.copy(adding = true).takesStops)
        assertTrue(plan.copy(choosing = true).takesStops)
        assertFalse(plan.copy(adding = true, stops = List(MAX_STOPS) { pin("stop $it") }).takesStops)
    }

    @Test
    fun theMapShowsTheSelectedRouteWhileChoosing() {
        val plan = RoadPlan(choices = listOf(choice(1.0), choice(2.0)), selected = 1, choosing = true)

        assertEquals(plan.choices[1].line, UiState(plan = plan).shownLine())
        assertEquals(emptyList<Point>(), UiState(plan = plan.copy(choosing = false)).shownLine())
    }

    @Test
    fun theBestOrderIsTakenOnlyWhenItIsAnOrderOfTheStops() {
        assertEquals(listOf(stops[2], stops[0], stops[1]), inOrder(stops, listOf(2, 0, 1)))
        assertNull(inOrder(stops, listOf(0, 1)))
        assertNull(inOrder(stops, listOf(0, 0, 1)))
        assertNull(inOrder(stops, listOf(0, 1, 3)))
    }

    @Test
    fun aPlanBeingPutTogetherNumbersItsStopsOnTheMap() {
        val state = UiState(plan = RoadPlan(destination = pin("end"), stops = stops, adding = true))

        assertEquals(stops.map { it.point }, state.stopsOnMap())
        assertTrue(UiState().stopsOnMap().isEmpty())
    }

    @Test
    fun aStopIsLeftOutOnlyOnARoadRouteAndNeverOnALineTheDriverBrought() {
        val drawn = LoadedRoute("drawn", 1_000.0, 0, emptyList(), stops = stops)
        val driving = UiState(phase = Phase.Driving, route = drawn)

        assertFalse(driving.canSkipStop())
        assertTrue(driving.copy(route = drawn.copy(calculated = true)).canSkipStop())
        assertTrue(driving.copy(plan = RoadPlan(destination = pin("end"))).canSkipStop())
        assertFalse(driving.copy(route = drawn.copy(calculated = true), demo = true).canSkipStop())
        assertFalse(driving.copy(route = drawn.copy(calculated = true), phase = Phase.Ready).canSkipStop())
    }

    @Test
    fun aSavedRouteIsNotOfferedAsAStop() {
        val route = SavedRoute("a", "Test", lengthMeters = 1.0, turns = 0, addedAtMillis = 0)
        val home = UiState(saved = listOf(route))
        assertEquals(listOf(route), home.forSearch().saved)
        assertEquals(emptyList<SavedRoute>(), home.copy(plan = RoadPlan(adding = true)).forSearch().saved)
    }
}
