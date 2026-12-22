package app.drawnway

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapTrafficTest {
    @Test
    fun withNoDownloadUnderWayNothingIsCountedOrRefused() {
        val budget = DownloadBudget()
        assertTrue(budget.take(Long.MAX_VALUE / 2))
        assertFalse(budget.spent())
    }

    @Test
    fun aDownloadTakesWhatItMayAndNotAByteMore() {
        val budget = DownloadBudget()
        budget.open(100)
        assertTrue(budget.take(60))
        assertTrue(budget.take(40))
        // All of it is used: the next request is refused before it is made.
        assertTrue(budget.spent())
        assertFalse(budget.take(1))
    }

    @Test
    fun anAnswerThatPassesTheLimitIsCutShort() {
        val budget = DownloadBudget()
        budget.open(100)
        assertTrue(budget.take(99))
        assertFalse(budget.spent())
        assertFalse(budget.take(2))
        assertTrue(budget.spent())
    }

    @Test
    fun theNextDownloadStartsWithAllItMayTakeAndTheMapIsFreeBetweenTwo() {
        val budget = DownloadBudget()
        budget.open(10)
        assertFalse(budget.take(11))
        budget.close()
        assertFalse(budget.spent())
        assertTrue(budget.take(1_000))
        budget.open(10)
        assertTrue(budget.take(10))
    }
}
