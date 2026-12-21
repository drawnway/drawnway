package app.drawnway.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class TraveledShareTest {
    @Test
    fun theShareGrowsAsTheDistanceLeftFalls() {
        assertEquals(0f, traveledShare(1_000.0, 1_000.0))
        assertEquals(0.25f, traveledShare(750.0, 1_000.0))
        assertEquals(1f, traveledShare(0.0, 1_000.0))
    }

    @Test
    fun positionsThatReadTheSameOnTheLineShareAValue() {
        assertEquals(traveledShare(9_000.2, 10_000.0), traveledShare(9_000.9, 10_000.0))
    }

    @Test
    fun valuesThatMakeNoSenseAreNoProgressAndNeverLeaveTheLine() {
        assertEquals(0f, traveledShare(null, 1_000.0))
        assertEquals(0f, traveledShare(500.0, 0.0))
        assertEquals(0f, traveledShare(Double.NaN, 1_000.0))
        assertEquals(0f, traveledShare(500.0, Double.NaN))
        assertEquals(0f, traveledShare(2_000.0, 1_000.0))
        assertEquals(1f, traveledShare(-50.0, 1_000.0))
    }
}
