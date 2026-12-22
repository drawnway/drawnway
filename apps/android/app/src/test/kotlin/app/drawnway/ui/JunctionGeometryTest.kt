package app.drawnway.ui

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JunctionGeometryTest {
    // About 111 m apart, along a meridian.
    private val line = (0..4).map { Point(lat = it * 0.001, lng = 0.0) }
    private val along = (0..4).map { it * 111.0 }

    @Test
    fun straightAheadIsUpAndRightIsPositive() {
        val (aheadX, aheadY) = branchOffset(0.0, 10f)
        assertEquals(0f, aheadX, 0.001f)
        assertEquals(-10f, aheadY, 0.001f)
        val (rightX, rightY) = branchOffset(90.0, 10f)
        assertEquals(10f, rightX, 0.001f)
        assertEquals(0f, rightY, 0.001f)
        assertEquals(10f, branchOffset(180.0, 10f).second, 0.001f)
    }

    @Test
    fun theWindowKeepsAPointBeyondEachSideOfTheTurn() {
        val window = requireNotNull(routeWindow(line, along, 222.0))
        assertEquals(line.subList(1, 4), window.line)
        assertEquals(111.0, window.atM, 0.001)
        assertNull(routeWindow(line, along.drop(1), 222.0))
    }

    @Test
    fun aRoadIsCutToWhatPassesTheBox() {
        val box = boxAround(listOf(Point(lat = 0.0, lng = 0.0)))
        val far = Point(lat = 0.0, lng = 0.01)
        val crossing = listOf(Point(lat = 0.0, lng = -0.01), far)
        assertEquals(listOf(crossing), roadRuns(crossing, box))
        assertEquals(emptyList<List<Point>>(), roadRuns(listOf(far, Point(lat = 0.0, lng = 0.02)), box))
    }

    @Test
    fun aTurnIsLookedAtAgainOnlyCloserAndWhileThereIsNoPicture() {
        val looks = JunctionLooks()
        val first = TurnAhead(alongM = 500.0, distanceM = 300.0, roundabout = false)
        looks.looked(first, found = false)
        assertEquals(false, looks.isDue(TurnAhead(501.0, 280.0, false)))
        assertEquals(true, looks.isDue(TurnAhead(501.0, 240.0, false)))
        looks.looked(first, found = true)
        assertEquals(false, looks.isDue(TurnAhead(500.0, 10.0, false)))
        assertEquals(true, looks.isDue(TurnAhead(900.0, 300.0, false)))
    }
}
