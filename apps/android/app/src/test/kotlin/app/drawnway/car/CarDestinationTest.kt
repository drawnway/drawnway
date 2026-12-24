package app.drawnway.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarDestinationTest {
    @Test
    fun coordinatesAreAPoint() {
        assertEquals(CarDestination.At("geo:-23.5614,-46.6559"), carDestination("geo:-23.5614,-46.6559"))
        assertEquals(CarDestination.At("geo:-23.5614,-46.6559"), carDestination("geo:0,0?q=-23.5614,-46.6559(Museum)"))
    }

    @Test
    fun aNameIsSearchedFor() {
        assertEquals(CarDestination.Named("Museu de Arte"), carDestination("geo:0,0?q=Museu+de%20Arte"))
    }

    @Test
    fun aBadlyEncodedNameIsTakenAsItCame() {
        assertEquals(CarDestination.Named("100%"), carDestination("geo:0,0?q=100%"))
    }

    @Test
    fun whatSaysNowhereIsRefused() {
        assertNull(carDestination("geo:0,0"))
        assertNull(carDestination("geo:0,0?q="))
        assertNull(carDestination("https://example.org"))
        assertNull(carDestination("geo:abc"))
    }
}
