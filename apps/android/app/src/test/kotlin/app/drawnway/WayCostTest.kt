package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal

class WayCostTest {
    private fun way(
        cost: String,
        toll: Boolean = false,
    ) = WayCost(BigDecimal(cost), "BRL", toll)

    @Test
    fun theCheapestIsNamedOnlyWhenNoMissingPriceCanChangeIt() {
        assertEquals(1, listOf(way("12.00"), way("9.50")).cheapest())
        assertEquals("the one with a toll costs even more", 1, listOf(way("12.00", toll = true), way("9.50")).cheapest())
        assertNull("its toll may make it the dearer one", listOf(way("12.00"), way("9.50", toll = true)).cheapest())
        assertNull("the same price", listOf(way("9.50"), way("9.50")).cheapest())
        assertNull("nothing to compare with", listOf(way("9.50")).cheapest())
        assertNull(emptyList<WayCost>().cheapest())
    }

    @Test
    fun thePartsAddUpToTheWhole() {
        for ((whole, people) in listOf("10.00" to 3, "0.01" to 4, "99.99" to 7, "50.00" to 1)) {
            val parts = sharesOf(BigDecimal(whole), people)
            assertEquals(people, parts.size)
            assertEquals(BigDecimal(whole), parts.reduce(BigDecimal::add))
        }
        assertEquals(listOf("3.34", "3.33", "3.33"), sharesOf(BigDecimal("10"), 3).map { it.toPlainString() })
    }
}
