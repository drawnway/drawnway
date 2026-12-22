package app.drawnway

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlacesTest {
    private val lookout = PlacePin(Point(-17.7134, 178.065), "Lookout", "a1")
    private val unnamed = PlacePin(Point(48.85837, 2.29448), null, "b2")

    @Test
    fun savedPlacesAreReadBackAsTheyWereWritten() {
        assertEquals(listOf(lookout, unnamed), decodePlaces(encodePlaces(listOf(lookout, unnamed))))
        assertEquals(emptyList<PlacePin>(), decodePlaces(""))
    }

    @Test
    fun aPlaceThatIsOnlyLookedAtIsNotWrittenAmongTheSavedOnes() {
        assertEquals(listOf(lookout), decodePlaces(encodePlaces(listOf(PlacePin(Point(1.0, 2.0)), lookout))))
    }

    @Test
    fun aNameCannotBreakTheLineItIsStoredOn() {
        val odd = lookout.copy(name = listOf("two", "lines").joinToString(System.lineSeparator()) + Char(9) + "tab")
        val read = decodePlaces(encodePlaces(listOf(odd, unnamed)))
        assertEquals(2, read.size)
        assertEquals(unnamed, read.last())
        assertTrue(
            read
                .first()
                .name
                .orEmpty()
                .startsWith("two"),
        )
    }

    @Test
    fun aLineThatIsNotAPlaceIsLeftOut() {
        val text = listOf("a1", "north", "2.0", "name").joinToString(Char(9).toString())
        assertEquals(emptyList<PlacePin>(), decodePlaces(text))
        assertEquals(emptyList<PlacePin>(), decodePlaces("only one field"))
    }

    @Test
    fun aPlaceFromAFileThatIsNotOnEarthOrHasNoEndIsLeftOut() {
        val tab = Char(9).toString()
        assertEquals(emptyList<PlacePin>(), decodePlaces(listOf("a1", "91.0", "2.0", "name").joinToString(tab)))
        assertEquals(emptyList<PlacePin>(), decodePlaces(listOf("a1", "1.0", "-180.5", "name").joinToString(tab)))
        assertEquals(emptyList<PlacePin>(), decodePlaces(listOf("x".repeat(65), "1.0", "2.0", "name").joinToString(tab)))
        val long = decodePlaces(listOf("a1", "1.0", "2.0", "n".repeat(500)).joinToString(tab)).single()
        assertEquals(80, long.name?.length)
    }

    @Test
    fun aRestoredPlaceIsAddedOnceAndTheSavedOnesStayAsTheyAre() {
        val renamed = lookout.copy(name = "Renamed since")
        val twin = unnamed.copy(id = "other-device")
        val fresh = PlacePin(Point(1.0, 2.0), "Well", "c3")
        val merged = mergePlaces(listOf(renamed, unnamed), listOf(lookout, twin, fresh, fresh, PlacePin(Point(3.0, 4.0))))
        assertEquals(listOf(renamed, unnamed, fresh), merged)
    }

    @Test
    fun aPlaceIsWrittenTheSameInEveryLanguageOfTheDevice() {
        val point = Point(-17.7134, 178.065)
        assertEquals("-17.71340, 178.06500", placeText(point))
        assertEquals("geo:-17.713400,178.065000", geoAddress(point))
        assertEquals("https://www.openstreetmap.org/?mlat=-17.71340&mlon=178.06500#map=16/-17.71340/178.06500", placeLink(point))
    }

    @Test
    fun aSharedPlaceCarriesItsNameWhereItIsAndALink() {
        val lines = placeShareText(lookout).lines()
        assertEquals(listOf("Lookout", "-17.71340, 178.06500"), lines.take(2))
        assertTrue(lines.last().startsWith("https://"))
        assertEquals(2, placeShareText(unnamed).lines().size)
    }
}
