package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.RoadChoice
import org.junit.Assert.assertEquals
import org.junit.Test

private fun way(lng: Double) = RoadChoice(ByteArray(0), listOf(Point(0.0, 0.0), Point(0.0, lng)), 60.0, 100.0, false, false, emptyList())

class CrossingsTest {
    @Test
    fun countsBelongToTheRoutesTheyWereAskedFor() {
        val plan = RoadPlan(choices = listOf(way(1.0), way(2.0)))

        assertEquals(listOf(3, null), plan.counted(plan.choices, listOf(3, null)).unlit)
        assertEquals(emptyList<Int?>(), plan.counted(listOf(way(1.0), way(2.0)), listOf(3, 1)).unlit)
    }
}
