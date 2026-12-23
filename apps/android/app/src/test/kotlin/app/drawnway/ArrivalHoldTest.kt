package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Test

class ArrivalHoldTest {
    @Test
    fun `an arrival wavering at the turn of a minute keeps one minute`() {
        var minute: Long? = null
        val shown =
            listOf(119.6, 120.4, 119.8, 121.0, 118.0).map { arrival ->
                val held = heldArrival(minute, 0.0, arrival)
                minute = held.minute
                held.minute
            }
        assertEquals(listOf(1L, 1L, 1L, 1L, 1L), shown)
    }

    @Test
    fun `a real change moves the minute and it does not come back for a small one`() {
        val later = heldArrival(1L, 0.0, 150.0)
        assertEquals(2L, later.minute)
        assertEquals(2L, heldArrival(later.minute, 0.0, 110.0).minute)
        assertEquals(1L, heldArrival(later.minute, 0.0, 90.0).minute)
    }

    @Test
    fun `the time left reads as the minute held, away from its ends`() {
        assertEquals(HeldArrival(1L, 115.0), heldArrival(1L, 0.0, 130.0))
        assertEquals(HeldArrival(2L, 65.0), heldArrival(2L, 60.0, 61.0))
        assertEquals(HeldArrival(1L, 90.0), heldArrival(null, 0.0, 90.0))
    }
}
