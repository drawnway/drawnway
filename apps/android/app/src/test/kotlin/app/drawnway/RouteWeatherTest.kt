package app.drawnway

import app.drawnway.core.WarningQuestion
import app.drawnway.core.WarningSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RouteWeatherTest {
    @Test
    fun `the service of the United States is asked about one rough place`() {
        val url = WarningQuestion(WarningSource.NWS, "40.0,-105.2").url()

        assertEquals("https://api.weather.gov/alerts/active?point=40.0,-105.2", url)
    }

    @Test
    fun `the service of Brazil learns no place`() {
        val url = WarningQuestion(WarningSource.INMET, null).url()

        assertFalse(url, url.contains('?'))
    }
}
