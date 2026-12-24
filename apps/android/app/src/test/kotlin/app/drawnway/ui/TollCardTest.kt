package app.drawnway.ui

import app.drawnway.core.TollAhead
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TollCardTest {
    private fun toll(distanceM: Double) = TollAhead(distanceM = distanceM, price = null, asOf = null)

    @Test
    fun aClosedTollStaysClosedOnTheWayToIt() {
        var closed: Double? = 400.0
        for (distance in listOf(380.0, 390.0, 200.0, 10.0)) {
            closed = closedToll(closed, toll(distance))
            assertEquals(distance, closed)
        }
    }

    @Test
    fun theNextTollIsShown() {
        assertNull(closedToll(5.0, toll(900.0)))
        assertNull(closedToll(5.0, null))
    }

    @Test
    fun aTollNobodyClosedIsShown() = assertNull(closedToll(null, toll(300.0)))
}
