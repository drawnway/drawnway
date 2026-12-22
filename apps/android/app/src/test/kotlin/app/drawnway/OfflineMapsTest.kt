package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineMapsTest {
    @Test
    fun thePartsOfARouteAreDownloadedInOrderAndEachOnce() {
        assertEquals(1, nextRoutePart(emptyList(), "Coast", 3))
        assertEquals(2, nextRoutePart(listOf("Coast 1/3"), "Coast", 3))
        // A part that was deleted is the next one again.
        assertEquals(2, nextRoutePart(listOf("Coast 1/3", "Coast 3/3"), "Coast", 3))
        assertNull(nextRoutePart(listOf("Coast 1/3", "Coast 2/3", "Coast 3/3"), "Coast", 3))
    }

    @Test
    fun thePartsOfAnotherRouteOrAnotherCutDoNotCount() {
        assertEquals(1, nextRoutePart(listOf("Hills 1/3"), "Coast", 3))
        // The same route cut into another number of parts covers other areas.
        assertEquals(1, nextRoutePart(listOf("Coast 1/2"), "Coast", 3))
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
    }
}
