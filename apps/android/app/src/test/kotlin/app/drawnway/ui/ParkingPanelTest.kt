package app.drawnway.ui

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Test

class ParkingPanelTest {
    @Test
    fun `a car park is looked up at the spot where it stands`() {
        assertEquals("https://www.google.com/maps/search/?api=1&query=48.858370,2.294480", googleMapsAt(Point(48.85837, 2.29448)))
    }

    @Test
    fun `the street is seen from the spot of the place`() {
        val link = "https://www.google.com/maps/@?api=1&map_action=pano&viewpoint=48.858370,2.294480"
        assertEquals(link, streetViewAt(Point(48.85837, 2.29448)))
    }

    @Test
    fun `the way to compare on Google Maps goes through the same stops`() {
        val (from, to) = Point(48.85837, 2.29448) to Point(48.86061, 2.33764)
        val base = "https://www.google.com/maps/dir/?api=1&travelmode=driving&origin=48.858370,2.294480&destination=48.860610,2.337640"

        assertEquals(base, googleRouteBetween(from, to, emptyList()))
        val stops = listOf(Point(48.87379, 2.29504), Point(48.86, 2.3))
        assertEquals("$base&waypoints=48.873790,2.295040%7C48.860000,2.300000", googleRouteBetween(from, to, stops))
    }
}
