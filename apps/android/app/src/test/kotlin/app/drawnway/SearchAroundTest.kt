package app.drawnway

import app.drawnway.core.MapArea
import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchAroundTest {
    private val town = MapArea(south = 48.8, west = 2.2, north = 48.9, east = 2.4)
    private val country = MapArea(south = 42.0, west = -5.0, north = 51.0, east = 8.0)
    private val here = Point(-23.56, -46.65)

    @Test
    fun theTownOnTheMapComesBeforeThePlaceOfTheDevice() {
        assertEquals(town.middle, searchAround(town) { here })
    }

    @Test
    fun aMapOfACountryOrNoMapLeavesThePlaceOfTheDevice() {
        assertEquals(here, searchAround(country) { here })
        assertEquals(here, searchAround(null) { here })
        assertNull(searchAround(null) { null })
    }
}
