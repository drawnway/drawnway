package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.RouteJoin
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

// Public places of Paris.
private val HOME = Point(48.8867, 2.3431)
private val START = Point(48.8606, 2.3376)
private val HALFWAY = Point(48.8656, 2.3212)
private val END = Point(48.8738, 2.2950)

class JoinRouteTest {
    private val line = listOf(START, HALFWAY, END)
    private val received = requireNotNull(drawingOn(line))

    @Test
    fun `the whole route comes after the way to its start, as it came`() {
        val joined = received.joined(Spot(HOME, "Home"), join = null)

        assertEquals(listOf(HOME, START, END), joined.trace.points)
        assertEquals(received.trace.legs, joined.trace.legs.drop(1))
        val asked = joined.pending()
        assertEquals(listOf(HOME, START), listOf(asked?.from, asked?.to))
        // The way there arrives as the line runs.
        assertEquals(line, asked?.onto)
    }

    @Test
    fun `joined on the way, only what is after that place is kept`() {
        val near = Point(48.8640, 2.3260)
        val joined = received.joined(Spot(HOME), RouteJoin(0u, listOf(near, HALFWAY, END), 900.0))

        assertEquals(listOf(HOME, near, END), joined.trace.points)
        val kept = joined.trace.legs.last() as DrawnLeg.ByHand
        assertEquals(listOf(near, HALFWAY, END), kept.line)
        assertTrue(kept.locked)
        assertEquals(received.trace, joined.undo().trace)
    }

    @Test
    fun `a route of several legs keeps those after the one joined, locked`() {
        val own = Drawing(followRoads = false).add(START).add(HALFWAY).add(END)
        val joined = own.joined(Spot(HOME), RouteJoin(1u, listOf(HALFWAY, END), 1_300.0))

        assertEquals(listOf(HOME, HALFWAY, END), joined.trace.points)
        assertTrue(
            joined.trace.legs
                .last()
                .locked,
        )
    }

    @Test
    fun `the way there gives up what it was asked for one by one, and the list last`() =
        runTest {
            val asked = mutableListOf<Pair<Boolean, Boolean>>()
            val leg = LegRequest(0, HOME, START, line)

            val road =
                legOrNearest(leg) { ask, keepOff ->
                    asked += ask.onto.isNotEmpty() to keepOff
                    line.takeIf { !keepOff }
                }

            assertEquals(line, road)
            assertEquals(listOf(true to true, false to true, true to false), asked)
        }

    @Test
    fun `a leg onto nothing never goes where the driver refuses`() =
        runTest {
            var asked = 0

            val road =
                legOrNearest(LegRequest(0, HOME, START)) { _, _ ->
                    asked++
                    null
                }

            assertNull(road)
            assertEquals(1, asked)
        }

    @Test
    fun `a driver right on the line gets what is left of it and no way there`() {
        val joined = received.joined(Spot(HALFWAY), RouteJoin(0u, listOf(HALFWAY, END), 1_300.0))

        assertEquals(listOf(HALFWAY, END), joined.trace.points)
        assertEquals(null, joined.pending())
    }

    @Test
    fun `a route with no room for a point keeps its line all the same`() {
        val many = (0 until MAX_DRAWN_POINTS).fold(Drawing(followRoads = false)) { drawn, at -> drawn.add(Point(48.0 + at / 100.0, 2.0)) }
        val joined = many.joined(Spot(HOME), join = null)

        assertEquals(MAX_DRAWN_POINTS, joined.trace.points.size)
        assertEquals(HOME, joined.trace.points.first())
        assertEquals(many.trace.line(), joined.trace.line().drop(1))
    }

    @Test
    fun `leaving from the very start changes nothing`() {
        assertSame(received.trace, received.joined(Spot(START), join = null).trace)
    }

    @Test
    fun `the way there is offered only for a brought route that starts elsewhere`() {
        val route = LoadedRoute(name = null, lengthMeters = 5_000.0, turns = 0, line = line, id = "a")

        assertTrue(route.startsAwayFrom(HOME))
        assertTrue(route.startsAwayFrom(null))
        assertFalse(route.startsAwayFrom(START))
        assertFalse(route.copy(calculated = true).startsAwayFrom(HOME))
    }

    @Test
    fun `a route turned round is joined from afar too, from what was its end`() {
        val back = LoadedRoute(name = null, lengthMeters = 5_000.0, turns = 0, line = line.reversed(), id = "a", reversed = true)
        assertTrue(back.startsAwayFrom(HOME))
        assertFalse(back.startsAwayFrom(END))

        val joined = received.turnedRound().joined(Spot(HOME), join = null)
        assertEquals(HOME, joined.trace.points.first())
        assertEquals(START, joined.trace.points.last())
        assertEquals(received.trace.line().reversed(), joined.trace.line().drop(1))
    }
}
