package app.drawnway.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RouteAnswerTest {
    @Test
    fun theSumSaysWhatIsInIt() {
        assertEquals(CostOf.Both, costOf(running = true, pricedTolls = true))
        assertEquals(CostOf.Running, costOf(running = true, pricedTolls = false))
        assertEquals(CostOf.Tolls, costOf(running = false, pricedTolls = true))
        assertNull(costOf(running = false, pricedTolls = false))
    }
}
