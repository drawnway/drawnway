package app.drawnway.ui

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Test

class ParkingPanelTest {
    @Test
    fun `a car park is looked up by its name around where it stands`() {
        assertEquals(
            "https://www.google.com/maps/search/Garage+%26+Co%2F2/@48.858370,2.294480,19z",
            googleMapsAround("Garage & Co/2", Point(48.85837, 2.29448)),
        )
    }
}
