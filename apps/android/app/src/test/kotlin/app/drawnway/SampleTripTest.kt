package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SampleTripTest {
    private val sample = LoadedRoute(name = "Sample", lengthMeters = 1.0, turns = 0, line = emptyList(), along = emptyList(), sample = true)

    @Test
    fun everyCountryHasASampleThatComesWithTheApp() {
        for (country in listOf("BR", "us", "ES", "MX", "CN", "JP", "FR", "")) {
            assertTrue(country, File("src/main/assets", sampleFor(country)).isFile)
        }
        assertEquals("samples/paris.gpx", sampleFor("ZA"))
    }

    @Test
    fun theSampleLeavesTheScreenWithItsDemo() {
        val over = UiState(phase = Phase.Driving, route = sample).stopped()
        assertEquals(Phase.Idle, over.phase)
        assertNull(over.route)
        val own = sample.copy(sample = false)
        assertEquals(own, UiState(phase = Phase.Driving, route = own).stopped().route)
    }
}
