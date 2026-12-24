package app.drawnway

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalMatchesTest {
    private val here = Point(-23.55, -46.63)
    private val far = PlacePin(Point(-23.60, -46.63), "São Judas")
    private val near = PlacePin(Point(-23.56, -46.63), "Sao Bento")
    private val inside = PlacePin(Point(-23.551, -46.63), "Loja São João")
    private val state = UiState(places = listOf(far, inside), recent = listOf(near))

    private fun names(text: String) = localMatches(text, state, here).map { it.name }

    @Test
    fun accentsAndCaseDoNotHideAPlace() {
        assertEquals("sao joao", plainText(" São João "))
    }

    @Test
    fun aNameThatBeginsWithTheTextGoesFirstThenTheNearest() {
        assertEquals(listOf("Sao Bento", "São Judas", "Loja São João"), names("são"))
    }

    @Test
    fun nothingTypedOffersThePlacesInTheirOrder() {
        assertEquals(listOf("São Judas", "Loja São João", "Sao Bento"), names(" "))
    }

    @Test
    fun aTextNoPlaceHasFindsNothing() {
        assertEquals(emptyList<String>(), names("rio"))
    }

    @Test
    fun distancesHoldAcrossTheDateLine() {
        assertEquals(111_195.0, metersApart(Point(0.0, 179.5), Point(0.0, -179.5)), 200.0)
        assertEquals(5_560.0, metersApart(here, far.point), 20.0)
        // Over the pole, and not along the parallel.
        assertEquals(6_671_700.0, metersApart(Point(60.0, -90.0), Point(60.0, 90.0)), 1_000.0)
    }
}
