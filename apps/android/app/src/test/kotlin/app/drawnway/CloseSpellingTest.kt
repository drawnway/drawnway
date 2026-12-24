package app.drawnway

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloseSpellingTest {
    @Test
    fun aMisspeltFavouriteIsFound() {
        val state = UiState(places = listOf(place("Parque Ibirapuera"), place("Museu do Ipiranga")))

        for (typed in listOf("ibirapeura", "Ibirapuéra", "ibrapuera", "parqe ibira", "ibirapuerra")) {
            assertEquals(typed, listOf("Parque Ibirapuera"), localMatches(typed, state, here = null).map { it.name })
        }
    }

    @Test
    fun aNameTypedRightHidesTheOnesOnlyCloseToIt() {
        val state = UiState(places = listOf(place("Casa Verde"), place("Caso Verde")))

        assertEquals(listOf("Casa Verde"), localMatches("casa", state, here = null).map { it.name })
    }

    @Test
    fun anotherWordIsNotASlip() {
        assertFalse(isCloseTo("rio", "rua"))
        assertFalse(isCloseTo("paulista", "ibirapuera"))
        assertFalse(isCloseTo("parque zoologico", "parque ibirapuera"))
        assertFalse(isCloseTo("...", "parque"))
        assertTrue(isCloseTo("zoolojico", "jardim zoologico"))
    }

    private fun place(name: String) = PlacePin(Point(-23.5614, -46.6559), name)
}
