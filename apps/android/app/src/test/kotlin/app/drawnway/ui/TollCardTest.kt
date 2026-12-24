package app.drawnway.ui

import app.drawnway.core.TollAhead
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TollCardTest {
    private fun toll(
        alongM: Double,
        distanceM: Double,
    ) = TollAhead(alongM = alongM, distanceM = distanceM, price = null, asOf = null)

    @Test
    fun aClosedTollStaysClosedOnTheWayToIt() {
        assertNull(openToll(toll(2_000.0, 400.0), closed = 2_000.0))
        assertNull(openToll(toll(2_000.0, 10.0), closed = 2_000.0))
    }

    @Test
    fun theNextTollIsShownEvenWhenNothingWasSeenBetweenTheTwo() {
        val next = toll(2_300.0, 300.0)
        assertEquals(next, openToll(next, closed = 2_000.0))
    }

    @Test
    fun aTollNobodyClosedIsShown() {
        val first = toll(2_000.0, 400.0)
        assertEquals(first, openToll(first, closed = null))
    }
}
