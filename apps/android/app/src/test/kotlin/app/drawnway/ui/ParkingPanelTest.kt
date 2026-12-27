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
}
