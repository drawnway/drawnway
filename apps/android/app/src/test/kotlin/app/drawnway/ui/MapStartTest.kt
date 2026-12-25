package app.drawnway.ui

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class MapStartTest {
    private val seen = SeenFrom(-23.5505, -46.6333, 12.5)

    @Test
    fun theLastPlaceComesBeforeTheLastViewAndTheCountry() {
        val country = countryView("BR")
        assertEquals(1.0, startView(Point(1.0, 2.0), seen, country)?.lat)
        assertEquals(seen, startView(null, seen, country))
        assertEquals(country, startView(null, null, country))
        assertNull(startView(null, null, null))
    }

    @Test
    fun aViewIsKeptAndReadBack() {
        assertEquals(seen, decodeView(encodeView(seen)))
    }

    @Test
    fun aDamagedViewIsNotShown() {
        for (text in listOf(null, "", "1,2", "91,0,3", "1,181,3", "1,2,99", "a,b,c", "0.0000,0.0000,0.00")) {
            assertNull(
                text,
                decodeView(text),
            )
        }
    }

    @Test
    fun countriesAreFoundWhateverTheCase() {
        for (code in listOf("BR", "us", "CN", "es")) assertNotNull(code, countryView(code))
        assertNull(countryView("XX"))
        assertNull(countryView(""))
    }
}
