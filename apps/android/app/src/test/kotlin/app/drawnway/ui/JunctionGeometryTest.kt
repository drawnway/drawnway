package app.drawnway.ui

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JunctionGeometryTest {
    // About 111 m apart, along a meridian.
    private val line = (0..4).map { Point(lat = it * 0.001, lng = 0.0) }
    private val along = (0..4).map { it * 111.0 }

    @Test
    fun thePictureIsTurnedSoThatTheDriverComesInFromBelow() {
        // In heading east, then to the south: a right turn.
        val meter = 1 / 111_195.0
        val turn = listOf(Point(0.0, -100 * meter), Point(0.0, 0.0), Point(-100 * meter, 0.0))
        val north = MapRoad(listOf(Point(0.0, 0.0), Point(50 * meter, 0.0)), major = true, level = 1)
        val east = MapRoad(listOf(Point(0.0, 0.0), Point(0.0, 50 * meter)), major = false, level = 0)

        // A street straight across the junction, with no point of its own there, and a viaduct over it.
        val across = MapRoad(listOf(Point(0.0, -80 * meter), Point(0.0, 80 * meter)), major = false, level = 0)
        val viaduct = MapRoad(listOf(Point(-20 * meter, -90 * meter), Point(-20 * meter, 90 * meter)), major = true, level = 2)

        val picture = junctionPicture(RouteWindow(turn, listOf(0.0, 100.0, 200.0), 100.0), listOf(viaduct, north, east, across))

        val (wayIn, node, wayOut) = picture.route
        assertSpot(0f, 100f, wayIn)
        assertSpot(0f, 0f, node)
        assertSpot(42f, 0f, wayOut)
        // The rest of the route goes on from the tip of the arrow.
        assertSpot(42f, 0f, picture.beyond.first())
        assertSpot(100f, 0f, picture.beyond.last())
        // What only passes by lies under those that meet, and of these the bridge is on top.
        val (passing, ground, bridge) = picture.layers
        assertEquals(listOf(false), passing.map { it.joined })
        assertEquals(listOf(true, true), ground.map { it.joined })
        assertSpot(-50f, 0f, bridge.single().line.last())
    }

    private fun assertSpot(
        x: Float,
        y: Float,
        spot: Spot,
    ) {
        assertEquals(x, spot.x, 0.1f)
        assertEquals(y, spot.y, 0.1f)
    }

    @Test
    fun theWindowKeepsAPointBeyondEachSideOfTheTurn() {
        val window = requireNotNull(routeWindow(line, along, 222.0))
        assertEquals(line.subList(1, 4), window.line)
        assertEquals(111.0, window.atM, 0.001)
        assertNull(routeWindow(line, along.drop(1), 222.0))
    }

    @Test
    fun theTurnIsPlacedByTheDistancesOfTheRouteAndNotOfTheLineDrawn() {
        // The full route winds: it is a fifth longer than the line drawn of it.
        val longer = along.map { it * 1.2 }
        val window = requireNotNull(routeWindow(line, longer, longer[2]))

        assertEquals(line[2].lat, window.pointAlong(window.atM).lat, 1e-9)
        assertEquals(line.subList(1, 3), window.upTo(window.atM).distinct())
        assertEquals(line[1], window.pointAlong(-5.0))
        assertEquals(line[3], window.pointAlong(1_000.0))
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
    fun aPlainJunctionIsSettledOnceItsRoadsAreThereAndNotBefore() {
        val window = requireNotNull(routeWindow(line, along, 222.0))
        val turn = TurnAhead(alongM = 222.0, distanceM = 200.0, roundabout = false)
        val there = MapRoad(line.subList(1, 4), major = false, level = 0)
        val elsewhere = MapRoad(line.map { Point(it.lat, it.lng + 0.001) }, major = false, level = 0)

        fun judged(
            roads: List<MapRoad>,
            hard: Boolean = false,
        ) = judge(window, roads, turn) { _, _ -> hard }

        assertEquals(JunctionAnswer.Unknown, judged(emptyList()))
        assertEquals(JunctionAnswer.Unknown, judged(listOf(elsewhere)))
        assertEquals(JunctionAnswer.Plain, judged(listOf(elsewhere, there)))
        assertTrue(judged(listOf(there), hard = true) is JunctionAnswer.Hard)
    }

    @Test
    fun theDistanceToAStretchIsToItsNearestPlaceAndNotToItsEnds() {
        val meter = 1 / 111_195.0
        val point = Point(0.0, 30 * meter)
        assertEquals(30.0, metersToStretch(point, Point(-500 * meter, 0.0), Point(500 * meter, 0.0)), 0.01)
        assertEquals(50.0, metersToStretch(point, Point(40 * meter, 0.0), Point(500 * meter, 0.0)), 0.01)
        assertEquals(30.0, metersToStretch(point, Point(0.0, 0.0), Point(0.0, 0.0)), 0.01)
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
        // The junction came to be known: judged once more, and only once.
        val plain = TurnAhead(500.0, 10.0, false, tricky = false)
        assertEquals(true, looks.isDue(plain))
        looks.looked(plain, found = true)
        assertEquals(false, looks.isDue(plain))
    }
}
