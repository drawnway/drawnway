package app.drawnway.ui

import app.drawnway.core.Point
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

    // 0.009 degrees of latitude per point: 1 km apart, 4 km in all.
    private val line = (0..4).map { Point(it * 0.009, 0.0) }
    private val measured = MeasuredLine(line, List(5) { it * 1_000.0 })

    @Test
    fun aPieceOfTheLineEndsExactlyWhereItWasCut() {
        val piece = measured.slice(500.0, 2_500.0)
        assertEquals(listOf(0.0045, 0.009, 0.018, 0.0225), piece.map { it.lat }.map { Math.round(it * 1e6) / 1e6 })
    }

    @Test
    fun aPieceNeverLeavesTheLine() {
        assertEquals(listOf(0.027, 0.036), measured.slice(3_000.0, 9_000.0).map { Math.round(it.lat * 1e6) / 1e6 })
        assertEquals(listOf(0.0, 0.009), measured.slice(-500.0, 1_000.0).map { Math.round(it.lat * 1e6) / 1e6 })
        assertEquals(emptyList<Point>(), measured.slice(2_000.0, 2_000.0))
        assertEquals(emptyList<Point>(), MeasuredLine(listOf(Point(0.0, 0.0)), listOf(0.0)).slice(0.0, 10.0))
    }

    @Test
    fun theVehicleIsWhereTheDistanceLeftPutsIt() {
        assertEquals(1_000.0, measured.traveled(3_000.0) ?: -1.0, 0.0)
        assertEquals(4_000.0, measured.traveled(-20.0) ?: -1.0, 0.0)
        assertEquals(null, measured.traveled(null))
        assertEquals(null, measured.traveled(Double.NaN))
    }
}
