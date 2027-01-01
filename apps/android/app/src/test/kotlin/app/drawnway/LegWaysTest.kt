package app.drawnway

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LegWaysTest {
    private fun at(east: Double) = Point(0.0, east)

    private val quick = SolvedLeg(listOf(at(1.0), at(2.0)), seconds = 60.0)
    private val scenic = SolvedLeg(listOf(at(1.0), Point(1.0, 1.5), at(2.0)), seconds = 90.0)

    /** Three legs along the roads, with the ways of the middle one asked for. */
    private val asked: Drawing =
        (0..3)
            .fold(Drawing()) { drawing, east -> drawing.add(at(east.toDouble())) }
            .answered(listOf(at(0.0), at(1.0)))
            .answered(quick.line, quick.seconds)
            .answered(listOf(at(2.0), at(3.0)))
            .let { checkNotNull(it.askingWays(1)).first }

    private val middle = asked.trace.legs[1].id

    /** Takes the answer for the leg asked about next. */
    private fun Drawing.answered(
        line: List<Point>,
        seconds: Double? = null,
    ) = solved(checkNotNull(pending()).id, line, seconds)

    @Test
    fun anotherWayIsTakenForOneLegAndTheOthersStay() {
        val offered = asked.withWays(middle, listOf(quick, scenic))
        assertEquals(0, offered.waysAt(1)?.chosen)

        val taken = offered.takingWay(1, 1)

        assertEquals(listOf(asked.trace.legs[0], asked.trace.legs[2]), listOf(taken.trace.legs[0], taken.trace.legs[2]))
        assertEquals(scenic.line, (taken.trace.legs[1] as DrawnLeg.Road).line)
        assertEquals(1, taken.waysAt(1)?.chosen)
        assertEquals(asked.trace, taken.undo().trace)
    }

    @Test
    fun oneWayAloneIsNoChoice() {
        // As it comes back from its file.
        val again = quick.copy(line = quick.line.map { Point(it.lat, it.lng + 1e-9) })
        assertEquals(emptyList<SolvedLeg>(), asked.withWays(middle, listOf(again)).waysAt(1)?.ways)
    }

    @Test
    fun theOnlyWayIsOfferedWhenItIsNotTheOneDrawn() {
        val offered = asked.withWays(middle, listOf(scenic)).waysAt(1)
        assertEquals(listOf(scenic), offered?.ways)
        assertNull(offered?.chosen)
    }

    @Test
    fun anAnswerForALegThatIsGoneIsDropped() {
        val moved = asked.move(1, at(1.1))

        assertNull(moved.withWays(middle, listOf(quick, scenic)).waysAt(1))
    }

    @Test
    fun aLockedLegHasNoOtherWays() {
        assertNull(asked.toggleLock(1).askingWays(1))
        assertTrue(asked.hasRoadAt(1))
    }

    @Test
    fun noAnswerIsNotTheSameAsNoOtherWay() {
        assertEquals(true, asked.withWays(middle, null).waysAt(1)?.failed)
        assertEquals(false, asked.withWays(middle, listOf(quick)).waysAt(1)?.failed)
    }
}
