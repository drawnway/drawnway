package app.drawnway.ui

import app.drawnway.Phase
import app.drawnway.PlacePin
import app.drawnway.UiState
import app.drawnway.core.Point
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
