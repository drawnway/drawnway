package app.drawnway.nav

import org.junit.Assert.assertEquals
import org.junit.Test

class HelpWaitTest {
    @Test
    fun `a silent receiver is helped at 5, 20 and 60 seconds and then each minute`() {
        val at = (0..4).runningFold(0L) { sum, given -> sum + helpWaitMs(given) }.drop(1)
        assertEquals(listOf(5_000L, 20_000L, 60_000L, 120_000L, 180_000L), at)
    }

    @Test
    fun `positions are asked for anew only once a cold start had its time`() {
        assertEquals(listOf(false, false, false, true, true), (0..4).map(::asksAnew))
    }
}
