package app.drawnway.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class VoiceCatalogTest {
    private fun voices(vararg perCountry: Pair<String, Int>) =
        perCountry.flatMap { (country, count) -> List(count) { "$country-${it + 1}" } }.sorted()

    private fun offered(
        voices: List<String>,
        home: String,
        kept: String? = null,
    ) = offeredVoices(voices, home, { it == kept }) { it.substringBefore('-') }

    @Test
    fun `no country is left out because others come first in the alphabet`() {
        val offered = offered(voices("AU" to 10, "GB" to 10, "IN" to 10, "US" to 10), home = "")

        assertEquals(12, offered.size)
        assertEquals(setOf("AU", "GB", "IN", "US"), offered.map { it.substringBefore('-') }.toSet())
    }

    @Test
    fun `the country of the device comes first with half of the list`() {
        val offered = offered(voices("AU" to 10, "GB" to 10, "US" to 10), home = "us")

        assertEquals(List(6) { "US" }, offered.take(6).map { it.substringBefore('-') })
        assertTrue(offered.containsAll(listOf("AU-1", "GB-1")))
        assertEquals(12, offered.size)
    }

    @Test
    fun `voices of one country stay together`() {
        val countries = offered(voices("ES" to 5, "MX" to 5, "US" to 5), home = "MX").map { it.substringBefore('-') }

        assertEquals(countries.distinct().size, countries.zipWithNext().count { (a, b) -> a != b } + 1)
    }

    @Test
    fun `a single country fills the list and a short list is whole`() {
        assertEquals(12, offered(voices("BR" to 20), home = "BR").size)
        assertEquals(voices("ES" to 2, "US" to 1), offered(voices("ES" to 2, "US" to 1), home = "BR"))
    }

    @Test
    fun `the voice in use is always on the list`() {
        val offered = offered(voices("AU" to 10, "GB" to 10, "US" to 10), home = "US", kept = "AU-9")

        assertTrue("AU-9" in offered)
        assertEquals(12, offered.size)
    }

    @Test
    fun `an accent is named in the language of the screen, or not at all`() {
        assertEquals("Estados Unidos", accentName("US", Locale.forLanguageTag("pt-BR")))
        assertNull(accentName("", Locale.ENGLISH))
        assertNull(accentName("QX", Locale.ENGLISH))
    }
}
