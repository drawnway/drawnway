package app.drawnway.ui

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Test

class MeasuredLineTest {
    @Test
    fun aDistanceLandsWhereTheCoreMeasuredItNotWhereTheDrawingWouldPutIt() {
        // The first stretch is 2 km of road drawn as 1 km: its small bends were taken out.
        val line = listOf(Point(0.0, 0.0), Point(0.0, 0.009), Point(0.0, 0.018))
        val measured = MeasuredLine(line, listOf(0.0, 2_000.0, 3_000.0))
        assertEquals(3_000.0, measured.lengthMeters, 0.0)

        // 1 km left is the corner between the two stretches, not a third of the way before it.
        val traveled = measured.traveled(1_000.0) ?: error("no place")
        val behind = measured.slice(0.0, traveled)
        assertEquals(0.009, behind.last().lng, 1e-9)

        val halfway = measured.slice(0.0, 1_000.0)
        assertEquals(0.0045, halfway.last().lng, 1e-9)
    }

    @Test
    fun withoutDistancesFromTheCoreTheLineIsMeasuredAsDrawn() {
        val line = listOf(Point(0.0, 0.0), Point(0.0, 0.009), Point(0.0, 0.018))
        for (distances in listOf(emptyList(), listOf(0.0, 5.0), listOf(0.0, 9.0, 3.0), listOf(0.0, Double.NaN, 3.0))) {
            val measured = MeasuredLine(line, distances)
            assertEquals(2_001.5, measured.lengthMeters, 1.0)
        }
    }

    @Test
    fun aCutOnAStretchAcrossThe180thMeridianStaysOnIt() {
        val line = listOf(Point(0.0, 179.99), Point(0.0, -179.99))
        val measured = MeasuredLine(line, listOf(0.0, 2_000.0))
        val half = measured.slice(0.0, 1_000.0).last()
        assertEquals(180.0, kotlin.math.abs(half.lng), 1e-9)
        val quarter = measured.slice(0.0, 500.0).last()
        assertEquals(179.995, quarter.lng, 1e-9)
        val late = measured.slice(0.0, 1_500.0).last()
        assertEquals(-179.995, late.lng, 1e-9)
    }
}
