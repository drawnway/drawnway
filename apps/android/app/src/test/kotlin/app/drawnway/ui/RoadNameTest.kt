package app.drawnway.ui

import app.drawnway.core.NamedRoad
import app.drawnway.core.NamedRoads
import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadNameTest {
    private val meter = 1 / 111_195.0

    private fun at(
        east: Double,
        north: Double,
    ) = Point(lat = north * meter, lng = east * meter)

    private fun northward(
        name: String,
        east: Double,
    ) = NamedRoad(name, listOf(listOf(at(east, -500.0), at(east, 500.0))))

    private fun roadUnder(
        at: Point,
        headingDeg: Double,
        roads: List<NamedRoad>,
        shown: String?,
    ): String? = NamedRoads(roads).use { it.under(at, headingDeg, shown) }

    private val main = northward("Main Street", 0.0)
    private val crossing = NamedRoad("Cross Street", listOf(listOf(at(-300.0, 0.0), at(300.0, 0.0))))

    @Test
    fun theRoadIsTheOneThatRunsTheWayTheVehicleDoes() {
        val roads = listOf(crossing, main)
        assertEquals("Main Street", roadUnder(at(2.0, 0.0), 0.0, roads, null))
        // Either way along it, and across the north where 359 degrees meets 1.
        assertEquals("Main Street", roadUnder(at(2.0, 0.0), 181.0, roads, null))
        assertEquals("Main Street", roadUnder(at(2.0, 0.0), 359.0, roads, null))
        assertEquals("Cross Street", roadUnder(at(2.0, 0.0), 90.0, roads, null))
    }

    @Test
    fun awayFromEveryNamedRoadThereIsNoName() {
        assertNull(roadUnder(at(40.0, 100.0), 0.0, listOf(main, crossing), "Main Street"))
        assertNull(roadUnder(at(0.0, 0.0), 0.0, emptyList(), null))
    }

    @Test
    fun aWideRoadNamedOnItsOtherCarriagewayIsStillNamed() {
        assertEquals("Main Street", roadUnder(at(24.0, 100.0), 0.0, listOf(main, crossing), null))
        // With two names in reach neither is known to be the one.
        assertNull(roadUnder(at(24.0, 100.0), 0.0, listOf(main, northward("Side Road", 45.0)), null))
        // One across is of another road.
        assertNull(roadUnder(at(24.0, 100.0), 90.0, listOf(main), null))
    }

    @Test
    fun ofTwoRoadsSideBySideTheOneShownStaysUntilTheOtherIsClearlyNearer() {
        val roads = listOf(main, northward("Side Road", 12.0))
        assertEquals("Main Street", roadUnder(at(7.0, 0.0), 0.0, roads, "Main Street"))
        assertEquals("Side Road", roadUnder(at(7.0, 0.0), 0.0, roads, null))
        assertEquals("Side Road", roadUnder(at(11.0, 0.0), 0.0, roads, "Main Street"))
    }

    @Test
    fun theMapIsReadAgainAfterAStretchOrAWhileWithNoName() {
        val reads = NameReads()
        assertTrue(reads.isDue(at(0.0, 0.0), nowMs = 0, found = false, named = false))
        reads.read(at(0.0, 0.0), nowMs = 1_000)
        assertFalse(reads.isDue(at(0.0, 990.0), nowMs = 60_000, found = true, named = true))
        assertTrue(reads.isDue(at(0.0, 1_001.0), nowMs = 2_000, found = true, named = true))
        assertFalse(reads.isDue(at(0.0, 20.0), nowMs = 2_000, found = false, named = false))
        assertTrue(reads.isDue(at(0.0, 20.0), nowMs = 6_000, found = false, named = false))
    }

    @Test
    fun withNoNameUnderTheVehicleTheMapIsReadAgainSoonerAsItLoadsWhatIsOnScreen() {
        val reads = NameReads()
        reads.read(at(0.0, 0.0), nowMs = 0)
        assertTrue(reads.isDue(at(0.0, 210.0), nowMs = 5_000, found = true, named = false))
        assertFalse(reads.isDue(at(0.0, 210.0), nowMs = 4_000, found = true, named = false))
        assertFalse(reads.isDue(at(0.0, 190.0), nowMs = 60_000, found = true, named = false))
        assertFalse(reads.isDue(at(0.0, 210.0), nowMs = 60_000, found = true, named = true))
    }
}
