package app.drawnway.nav

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DemoDriveTest {
    // About 1113 m east along the equator, then about 1113 m north.
    private val corner = listOf(Point(0.0, 0.0), Point(0.0, 0.01), Point(0.01, 0.01))

    @Test
    fun theDemoGoesFromTheFirstPointToTheLastAtEvenSteps() {
        val positions = demoPositions(corner, 100.0).toList()
        assertEquals(corner.first(), positions.first().point)
        assertEquals(corner.last(), positions.last().point)
        // 2226 m in steps of 100 m, plus the end.
        assertEquals(24, positions.size)
        assertEquals(0.0, positions[5].point.lat, 1e-9)
        assertEquals(500.0 / 111_320.0, positions[5].point.lng, 1e-9)
    }

    @Test
    fun theVehiclePointsAlongTheStretchItIsOn() {
        val positions = demoPositions(corner, 100.0).toList()
        assertEquals(90.0, positions[3].bearingDeg, 0.01)
        assertEquals(0.0, positions[20].bearingDeg, 0.01)
        assertEquals(0.0, positions.last().bearingDeg, 0.01)
    }

    @Test
    fun aStepLongerThanAStretchStillEndsOnTheLastPoint() {
        val positions = demoPositions(corner, 1_500.0).toList()
        assertEquals(3, positions.size)
        assertTrue(positions[1].point.lat > 0.0)
        assertEquals(0.01, positions[1].point.lng, 1e-9)
    }

    @Test
    fun aLineThatCannotBeDrivenGivesNothing() {
        assertTrue(demoPositions(listOf(Point(1.0, 1.0)), 10.0).none())
        assertTrue(demoPositions(corner, 0.0).none())
    }

    @Test
    fun aLineAcrossTheDateLineIsDrivenTheShortWay() {
        val across = listOf(Point(0.0, 179.99), Point(0.0, -179.99))
        val positions = demoPositions(across, 500.0).toList()
        assertEquals(90.0, positions.first().bearingDeg, 0.01)
        assertTrue(positions.size in 5..7)
    }
}
