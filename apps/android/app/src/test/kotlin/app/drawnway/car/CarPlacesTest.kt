package app.drawnway.car

import app.drawnway.PlaceMark
import app.drawnway.PlacePin
import app.drawnway.R
import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Test

class CarPlacesTest {
    private val museum = PlacePin(Point(-23.5614, -46.6559), "Museum", "1")
    private val other = PlacePin(Point(1.0, 1.0), "Other", "2")
    private val recent = PlacePin(Point(2.0, 2.0), "Recent")

    @Test
    fun homeComesFirstAndARecentPlaceAlreadySavedIsLeftOut() {
        val offered = carPlaces(listOf(museum, other), mapOf(PlaceMark.Home to "2"), listOf(museum.copy(id = null), recent))
        assertEquals(listOf(R.string.place_home to other, null to museum, R.string.car_recent to recent), offered)
    }

    @Test
    fun withNothingSavedThereIsNothingToOffer() {
        assertEquals(emptyList<Pair<Int?, PlacePin>>(), carPlaces(emptyList(), emptyMap(), emptyList()))
    }
}
