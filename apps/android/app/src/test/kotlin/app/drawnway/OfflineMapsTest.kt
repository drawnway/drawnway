package app.drawnway

import app.drawnway.core.MapArea
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OfflineMapsTest {
    private val first = MapArea(0.0, 0.0, 1.0, 1.0)
    private val second = MapArea(1.0, 1.0, 2.0, 2.0)
    private val third = MapArea(2.0, 2.0, 3.0, 3.0)

    private fun lines(vararg lines: String): String = lines.joinToString('\n'.toString())

    @Test
    fun thePartsOfARouteAreDownloadedInOrderAndEachOnce() {
        val parts = listOf(first, second, third)
        assertEquals(1, nextRoutePart(emptySet(), parts))
        assertEquals(2, nextRoutePart(setOf(first), parts))
        // A part that was deleted is the next one again.
        assertEquals(2, nextRoutePart(setOf(first, third), parts))
        assertNull(nextRoutePart(setOf(first, second, third), parts))
    }

    @Test
    fun theDayAndNightStylesReadFromTheSameAddresses() {
        // A map is downloaded for the day style and shown in either. That holds only while
        // both read the same tiles and letters: a style changed alone must fail here.
        val styles = File("src/main/assets/styles")
        val day = styleSources(File(styles, "driving-day.json").readBytes())
        assertEquals(day, styleSources(File(styles, "driving-night.json").readBytes()))
    }

    @Test
    fun aRouteMapIsCalledKeptOnlyWhenSomeOfItIs() {
        val parts = listOf(first, second)
        assertEquals(Note.MapKept, routeMapNote(setOf(first, second), emptySet(), parts, complete = true))
        assertEquals(Note.MapKeptPartly, routeMapNote(setOf(first, second), emptySet(), parts, complete = false))
        assertEquals(Note.MapKeptPartly, routeMapNote(setOf(first), setOf(second), parts, complete = true))
        // Its only part was too heavy: nothing is on the device, so nothing is reported as kept.
        assertNull(routeMapNote(emptySet(), setOf(first), listOf(first), complete = true))
        assertNull(routeMapNote(setOf(third), setOf(first, second), parts, complete = true))
    }

    @Test
    fun aRouteDrivenTheOtherWayOrAnotherOfTheSameNameIsNotTakenForKept() {
        // The way back is cut from the other end, so its first part is not the one kept.
        assertEquals(1, nextRoutePart(setOf(first), listOf(third, second, first).map { it.copy(north = it.north + 0.5) }))
        // What is kept counts wherever it comes in the route.
        assertEquals(2, nextRoutePart(setOf(third), listOf(third, second, first)))
    }

    @Test
    fun aLongRouteNameGivesWayToTheCountOfItsParts() {
        assertEquals("Coast 2/3", routePartName("Coast", 2, 3))
        val long = routePartName("x".repeat(120), 12, 140)
        assertTrue(long, long.endsWith(" 12/140"))
        assertEquals(80, long.length)
    }

    @Test
    fun whatIsWrittenOnAKeptPartIsReadBackAsItWas() {
        val mark = KeptMark("Coast, the long way 1/3", MapArea(-17.8249, 177.25, -17.75, 179.99999999999997), "a1b2", done = false)
        assertEquals(mark, decodeKept(encodeKept(mark)))
        assertEquals(mark.copy(done = true), decodeKept(encodeKept(mark.copy(done = true))))
        // A name is kept on one line, whatever was typed into it.
        assertEquals("two lines", decodeKept(encodeKept(mark.copy(name = lines("two", "lines"))))?.name)
    }

    @Test
    fun aPartTheAppDidNotMarkIsNotTakenForAWholeOne() {
        assertNull(decodeKept("Map area".encodeToByteArray()))
        assertNull(decodeKept(ByteArray(0)))
        assertNull(decodeKept(lines("1", "done", "1.0,2.0,north,4.0", "a1b2", "name").encodeToByteArray()))
        assertNull(decodeKept(lines("2", "done", "1.0,2.0,3.0,4.0", "a1b2", "name").encodeToByteArray()))
    }

    @Test
    fun aStyleThatChangedGoesByAnotherAddressAndTheSameStyleByTheSameOne() {
        val day = styleAddress("""{"version":8}""".encodeToByteArray())
        assertEquals(day, styleAddress("""{"version":8}""".encodeToByteArray()))
        assertNotEquals(day, styleAddress("""{"version":8,"layers":[]}""".encodeToByteArray()))
        assertTrue(day, day.startsWith("https://style.drawnway.invalid/"))
    }

    @Test
    fun aStyleThatOnlyLooksDifferentReadsFromTheSameAddresses() {
        val tiles = """"sources":{"map":{"url":"https://tiles.example.org/planet"}}"""
        val fonts = """"glyphs":"https://tiles.example.org/fonts/{fontstack}/{range}.pbf""""
        val day = "{$tiles,$fonts,${""""layers":[]"""}}"
        val repainted = "{$tiles,$fonts,${""""layers":[{"id":"water"}]"""}}"
        val moved = day.replace("planet", "planet-2")
        assertEquals(styleSources(day.encodeToByteArray()), styleSources(repainted.encodeToByteArray()))
        assertNotEquals(styleSources(day.encodeToByteArray()), styleSources(moved.encodeToByteArray()))
    }

    @Test
    fun aDownloadCutShortGoesAndAnOlderMapStaysUntilItsBoxIsKeptAgain() {
        val whole = KeptMark("a", first, "now", done = true)
        val older = KeptMark("b", second, "before", done = true)
        val found = sortFound(listOf(1 to whole, 2 to older, 3 to whole.copy(done = false), 4 to null), "now")
        assertEquals(listOf(1 to whole, 2 to older), found.shown)
        assertEquals(listOf(3, 4), found.gone)
        assertTrue(found.cutShort)

        val renewed = sortFound(listOf(2 to older, 5 to older.copy(source = "now")), "now")
        assertEquals(listOf(5), renewed.shown.map { it.first })
        assertEquals(listOf(2), renewed.gone)
        assertFalse(renewed.cutShort)
    }

    @Test
    fun theShareOfADownloadIsUnknownUntilTheServerSaysHowMuchThereIs() {
        assertNull(downloadShare(0, 0))
        assertEquals(0.25f, downloadShare(5, 20))
        // The count can pass the estimate. The bar does not.
        assertEquals(1f, downloadShare(25, 20))
    }

    @Test
    fun oneDownloadRunsAtATimeAndTheNextWaitsAWhile() {
        assertTrue(mayDownload(running = false, nowMs = 0, lastEndedMs = null))
        assertFalse(mayDownload(running = true, nowMs = 0, lastEndedMs = null))
        // Taps in a row after a download must not reach the server as one long run.
        assertFalse(mayDownload(running = false, nowMs = 1_000 + DOWNLOAD_GAP_MS - 1, lastEndedMs = 1_000))
        assertTrue(mayDownload(running = false, nowMs = 1_000 + DOWNLOAD_GAP_MS, lastEndedMs = 1_000))
        // A clock set back must not hold the next download up for good.
        assertTrue(mayDownload(running = false, nowMs = 500, lastEndedMs = 1_000))
    }
}
