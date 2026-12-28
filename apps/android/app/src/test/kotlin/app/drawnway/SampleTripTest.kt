package app.drawnway

import app.drawnway.core.Point
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SampleTripTest {
    private val route = LoadedRoute(name = null, lengthMeters = 900.0, turns = 2, line = emptyList())

    @Test
    fun onlyARouteThatCouldNotBePutBackIsDrivenInTheSteadOfTheSample() {
        assertTrue(route.isNowhereElse())
        assertFalse("a saved one is opened again", route.copy(id = "saved").isNowhereElse())
        assertFalse("a place is headed for again", route.copy(toPlace = Point(1.0, 1.0)).isNowhereElse())
        assertFalse("the sample itself", route.copy(sample = true).isNowhereElse())
    }
}
