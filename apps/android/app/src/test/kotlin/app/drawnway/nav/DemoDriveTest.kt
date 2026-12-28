package app.drawnway.nav

import app.drawnway.core.LocationFix
import app.drawnway.core.Point
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DemoDriveTest {
    // About 1113 m east along the equator, then about 1113 m north.
    private val corner = listOf(Point(0.0, 0.0), Point(0.0, 0.01), Point(0.01, 0.01))

    @Test
    fun theDemoGoesFromTheFirstPointToTheLastAtEvenSteps() {
        val positions = demoPositions(corner) { 100.0 }.toList()
        assertEquals(corner.first(), positions.first().point)
        assertEquals(corner.last(), positions.last().point)
        // 2226 m in steps of 100 m, plus the end.
        assertEquals(24, positions.size)
        assertEquals(0.0, positions[5].point.lat, 1e-9)
        assertEquals(500.0 / 111_320.0, positions[5].point.lng, 1e-9)
    }

    @Test
    fun theVehiclePointsAlongTheStretchItIsOn() {
        val positions = demoPositions(corner) { 100.0 }.toList()
        assertEquals(90.0, positions[3].bearingDeg, 0.01)
        assertEquals(0.0, positions[20].bearingDeg, 0.01)
        assertEquals(0.0, positions.last().bearingDeg, 0.01)
    }

    @Test
    fun aStepLongerThanAStretchStillEndsOnTheLastPoint() {
        val positions = demoPositions(corner) { 1_500.0 }.toList()
        assertEquals(3, positions.size)
        assertTrue(positions[1].point.lat > 0.0)
        assertEquals(0.01, positions[1].point.lng, 1e-9)
    }

    @Test
    fun aLineThatCannotBeDrivenGivesNothing() {
        assertTrue(demoPositions(listOf(Point(1.0, 1.0))) { 10.0 }.none())
        assertTrue(demoPositions(corner) { 0.0 }.none())
    }

    @Test
    fun aLineAcrossTheDateLineIsDrivenTheShortWay() {
        val across = listOf(Point(0.0, 179.99), Point(0.0, -179.99))
        val positions = demoPositions(across) { 500.0 }.toList()
        assertEquals(90.0, positions.first().bearingDeg, 0.01)
        assertTrue(positions.size in 5..7)
    }

    @Test
    fun aPausedDemoWaitsWhereItIsAndGoesOnFromThere() =
        runTest {
            val fixes = mutableListOf<LocationFix>()
            val demo = DemoDrive(backgroundScope, StandardTestDispatcher(testScheduler)) { 0u }
            assertTrue(demo.start(corner, { null }) { fixes += it })
            delay(2_500)
            assertEquals(3, fixes.size)

            demo.pause(true)
            delay(60_000)
            assertEquals(3, fixes.size)

            demo.pause(false)
            delay(1_000)
            // The next place along the line, not one a minute further on.
            assertEquals(4, fixes.size)
            assertEquals(3 * 16.7 / 111_320.0, fixes.last().lng, 1e-6)
            demo.stop()
        }

    @Test
    fun theDemoKeepsToTheLimitWhereItIs() =
        runTest {
            var limit: Int? = null
            val fixes = mutableListOf<LocationFix>()
            val demo = DemoDrive(backgroundScope, StandardTestDispatcher(testScheduler)) { 0u }
            assertTrue(demo.start(corner, { limit }) { fixes += it })
            delay(500)
            limit = 36
            delay(2_000)
            demo.stop()

            val slowed = 32.5 / 3.6
            assertEquals(listOf(16.7, slowed, slowed), fixes.map { it.speedMps })
            assertEquals(slowed / 111_320.0, fixes[2].lng - fixes[1].lng, 1e-6)
        }

    @Test
    fun theDemoNeverStandsStillNorGoesFasterThanItsOwnSpeed() {
        assertEquals(0.5, demoSpeedMps(0), 0.0)
        assertEquals(2.5 / 3.6, demoSpeedMps(5), 1e-9)
        assertEquals(16.7, demoSpeedMps(120), 0.0)
    }

    @Test
    fun theDemoIsFarEnoughUnderTheLimitForAWarningToEnd() {
        for (limit in 10..60 step 5) assertTrue("$limit", demoSpeedMps(limit) * 3.6 < limit - 3)
    }
}
