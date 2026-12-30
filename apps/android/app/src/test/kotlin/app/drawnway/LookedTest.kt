package app.drawnway

import app.drawnway.core.Tolls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private val NO_TOLLS = Tolls(plazas = emptyList(), points = 0u, priced = 0u, sums = emptyList(), asOf = null, passes = emptyList())

class LookedTest {
    @Test
    fun `crossings read with no network do not hide that the rest was not answered`() {
        assertTrue(Looked(crossings = 4).isMissing(countCrossings = true))
        assertTrue(Looked(climbMeters = 12.0).isMissing(countCrossings = false))
    }

    @Test
    fun `crossings nobody asked for are not missing`() {
        val told = Looked(tolls = NO_TOLLS, climbMeters = 0.0)
        assertFalse(told.isMissing(countCrossings = false))
        assertTrue(told.isMissing(countCrossings = true))
    }

    @Test
    fun `another try keeps what the one before told`() {
        val before = Looked(crossings = 4, climbMeters = 10.0)
        assertEquals(Looked(crossings = 4, tolls = NO_TOLLS, climbMeters = 12.0), Looked(tolls = NO_TOLLS, climbMeters = 12.0).or(before))
        assertEquals(before, before.or(null))
    }
}
