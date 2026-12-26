package app.drawnway

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Test

class RouteCompareTest {
    private fun better(
        first: Measures,
        second: Measures,
    ) = compareRows(first, second).associate { it.measure to it.better }

    @Test
    fun lessWinsInEveryMeasure() {
        val quick = Measures(seconds = 600.0, lengthMeters = 9_000.0, crossings = 4, tollPoints = 1, climbMeters = 80.0)
        val calm = Measures(seconds = 900.0, lengthMeters = 7_000.0, crossings = 1, tollPoints = 0, climbMeters = 200.0)

        assertEquals(
            mapOf(
                Measure.Time to Better.First,
                Measure.Length to Better.Second,
                Measure.Crossings to Better.Second,
                Measure.Tolls to Better.Second,
                Measure.Climb to Better.First,
            ),
            better(quick, calm),
        )
    }

    @Test
    fun aValueNotKnownMarksNeither() {
        val known = Measures(seconds = 600.0, crossings = 0)
        val unknown = Measures()

        assertEquals(setOf(Better.Neither), better(known, unknown).values.toSet())
        assertEquals(setOf(Better.Neither), better(unknown, known).values.toSet())
        assertEquals(null, compareRows(known, unknown).first { it.measure == Measure.Crossings }.second)
    }

    @Test
    fun aDifferenceTooSmallToTellMarksNeither() {
        val one = Measures(seconds = 600.0, lengthMeters = 9_000.0, climbMeters = 80.0)
        val other = Measures(seconds = 640.0, lengthMeters = 9_080.0, climbMeters = 88.0)

        assertEquals(setOf(Better.Neither), better(one, other).values.toSet())
    }

    @Test
    fun theTwoDrawnPartsMeetAtTheCut() {
        val line = listOf(Point(-23.561, -46.656), Point(-23.561, -46.655), Point(-23.561, -46.654))

        val (before, after) = splitAt(line, listOf(0.0, 100.0, 200.0), 150.0)

        assertEquals(3, before.size)
        assertEquals(before.last(), after.first())
        assertEquals(-46.6545, before.last().lng, 1e-9)
        assertEquals(line.last(), after.last())
    }

    @Test
    fun aCutOverTheDateLineStaysOnTheRoute() {
        val (before, _) = splitAt(listOf(Point(0.0, 179.99), Point(0.0, -179.99)), listOf(0.0, 100.0), 75.0)
        assertEquals(-179.995, before.last().lng, 1e-9)
    }
}
