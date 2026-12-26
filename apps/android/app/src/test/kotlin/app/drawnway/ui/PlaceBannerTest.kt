package app.drawnway.ui

import app.drawnway.NearbyState
import app.drawnway.NearbyTarget
import app.drawnway.Phase
import app.drawnway.PlacePin
import app.drawnway.Rehearsal
import app.drawnway.UiState
import app.drawnway.core.NearbyKind
import app.drawnway.core.NearbyPlace
import app.drawnway.core.Point
import app.drawnway.core.RehearsalStop
import app.drawnway.core.Sign
import app.drawnway.listsPlaces
import app.drawnway.offersParking
import app.drawnway.pickedParking
import app.drawnway.routeTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.maplibre.geojson.LineString

class PlaceBannerTest {
    @Test
    fun theSideSaidIsTheQuarterThePlaceIsIn() {
        assertEquals(Side.Ahead, sideOf(0f))
        assertEquals(Side.Ahead, sideOf(44f))
        assertEquals(Side.Right, sideOf(45f))
        assertEquals(Side.Right, sideOf(134f))
        assertEquals(Side.Behind, sideOf(180f))
        assertEquals(Side.Left, sideOf(270f))
        assertEquals(Side.Ahead, sideOf(316f))
        assertEquals(Side.Ahead, sideOf(359.9f))
    }

    @Test
    fun theArrowMovesInStepsAndNeverShowsAFullTurn() {
        assertEquals(90f, arrowStep(91.9f), TINY)
        assertEquals(95f, arrowStep(93f), TINY)
        assertEquals(0f, arrowStep(359f), TINY)
        // The side is that of the angle, not of the step the arrow is drawn at.
        assertEquals(Toward(45f, Side.Ahead), toward(43f))
        assertEquals(Toward(45f, Side.Right), toward(46f))
    }

    @Test
    fun theLineToThePlaceStartsAtTheVehicleAndIsNotDrawnBeforeItIsFound() {
        val place = Point(lat = 48.85837, lng = 2.29448)
        assertTrue(toPlaceGeoJson(null, place).features().orEmpty().isEmpty())
        assertTrue(toPlaceGeoJson(place, place).features().orEmpty().isEmpty())
        val line =
            toPlaceGeoJson(Point(lat = 48.8616, lng = 2.2893), place)
                .features()
                .orEmpty()
                .single()
                .geometry() as LineString
        assertEquals(listOf(2.2893, 2.29448), line.coordinates().map { it.longitude() })
        assertEquals(listOf(48.8616, 48.85837), line.coordinates().map { it.latitude() })
    }

    @Test
    fun theCarParksAtTheEndAreFramedWithItAndNotTheWholeRoute() {
        val end = Point(lat = 48.85837, lng = 2.29448)
        val lots =
            listOf(Point(48.8590, 2.2960), Point(48.8570, 2.2930)).map {
                NearbyPlace(null, NearbyKind.PARKING, it, 10.0, 10.0, null, null, null)
            }
        val route = routeTo(PlacePin(end, "Tower"))
        val asked = NearbyState(route, open = true, target = NearbyTarget.Destination, asking = true)
        val ready = UiState(phase = Phase.Ready, route = route, nearby = asked)

        fun at(nearby: NearbyState) = placeTarget(ready.copy(nearby = nearby)) {}
        // While they are looked for, the end alone.
        assertEquals(end, at(asked).focus)
        val listed = at(asked.copy(places = lots, asking = false))
        assertEquals(listOf(end) + lots.map { it.position }, listed.area)
        assertNull(listed.focus)
        assertEquals(listOf(end, lots[1].position), at(asked.copy(places = lots, open = false, focus = lots[1])).area)
        assertTrue(at(NearbyState()).area.isEmpty())
        // The one picked is told of in the panel, off the map, and only before the trip.
        val picked = ready.copy(nearby = asked.copy(places = lots, open = false, focus = lots[1]))
        assertEquals(lots[1], picked.pickedParking())
        assertNull(picked.copy(phase = Phase.Driving).pickedParking())
        assertNull(picked.copy(nearby = picked.nearby.copy(target = NearbyTarget.Parking)).pickedParking())
        // Its list is in the panel until the trip begins, so that the map can be moved. The choice of what to list is not.
        val inPanel = ready.copy(nearby = asked.copy(open = true))
        assertTrue(inPanel.listsPlaces())
        assertTrue(!inPanel.copy(phase = Phase.Driving).listsPlaces())
        assertTrue(!inPanel.copy(nearby = inPanel.nearby.copy(target = null)).listsPlaces())
        assertTrue(!picked.listsPlaces())
        // The look at the junctions goes first.
        assertTrue(ready.offersParking())
        val rehearsal = Rehearsal(route.load, listOf(RehearsalStop(end, 90.0, Sign.LEFT, 100.0, null)))
        assertTrue(placeTarget(ready.copy(nearby = asked.copy(places = lots), rehearsal = rehearsal)) {}.area.isEmpty())
        assertTrue(!ready.copy(rehearsal = rehearsal).offersParking())
        // On the way the map follows the vehicle.
        assertTrue(placeTarget(ready.copy(phase = Phase.Driving, nearby = asked.copy(places = lots))) {}.area.isEmpty())
    }

    @Test
    fun acrossTheLineWhereEastMeetsWestTheLineToThePlaceGoesTheShortWay() {
        fun ends(
            from: Double,
            to: Double,
        ): List<Double> {
            val line = toPlaceGeoJson(Point(lat = -17.0, lng = from), Point(lat = -17.1, lng = to)).features().orEmpty().single()
            return (line.geometry() as LineString).coordinates().map { it.longitude() }
        }
        assertEquals(listOf(179.9, 180.2), ends(179.9, -179.8).map { Math.round(it * 10) / 10.0 })
        assertEquals(listOf(-179.9, -180.2), ends(-179.9, 179.8).map { Math.round(it * 10) / 10.0 })
        // Half the globe apart or less, the place is where it is written.
        assertEquals(listOf(-90.0, 90.0), ends(-90.0, 90.0))
    }

    private companion object {
        const val TINY = 0.001f
    }

    @Test
    fun onTheWayToAPlaceTheMapStaysWithTheVehicle() {
        val place = Point(48.85837, 2.29448)
        val ready = UiState(phase = Phase.Ready, route = routeTo(PlacePin(place)))
        // Before the start and after the arrival the map looks at the place.
        assertEquals(place, placeTarget(ready) {}.focus)
        assertEquals(place, placeTarget(ready.copy(phase = Phase.Arrived)) {}.focus)
        assertNull(placeTarget(ready) {}.toward)
        // Under way it does not: the camera follows the vehicle, and the line leads to the place.
        val driving = placeTarget(ready.copy(phase = Phase.Driving)) {}
        assertNull(driving.focus)
        assertEquals(place, driving.toward)
    }
}
