package app.drawnway.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class OpeningTest {
    @Test
    fun theStrokesAreWrittenOneAfterTheOther() {
        val lengths = listOf(10f, 30f)

        assertEquals(listOf(0f, 0f), strokeShares(lengths, 0f))
        assertEquals(listOf(0.5f, 0f), strokeShares(lengths, 0.125f))
        assertEquals(listOf(1f, 0.5f), strokeShares(lengths, 0.625f))
        assertEquals(listOf(1f, 1f), strokeShares(lengths, 2f))
    }

    @Test
    fun aPartOfTheSceneStaysWithinItsTime() {
        assertEquals(0f, partOf(0.1f, 0.2f, 0.6f), 0f)
        assertEquals(0.5f, partOf(0.4f, 0.2f, 0.6f), 1e-6f)
        assertEquals(1f, partOf(0.9f, 0.2f, 0.6f), 0f)
    }
}
