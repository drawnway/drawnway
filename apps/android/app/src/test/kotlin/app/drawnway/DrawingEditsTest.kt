package app.drawnway

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

// Public landmarks of Paris.
private val TOWER = Point(48.8584, 2.2945)
private val ARCH = Point(48.8738, 2.2950)
private val LOUVRE = Point(48.8606, 2.3376)
private val NOTRE_DAME = Point(48.8530, 2.3499)

class DrawingEditsTest {
    private fun drawn(vararg points: Point): Drawing = points.fold(Drawing(followRoads = false)) { drawing, point -> drawing.add(point) }

    private val three = drawn(TOWER, ARCH, LOUVRE)

    @Test
    fun `a point put on a leg splits it in two and leaves the others`() {
        val pulled = three.insert(0, NOTRE_DAME)

        assertEquals(listOf(TOWER, NOTRE_DAME, ARCH, LOUVRE), pulled.trace.points)
        assertEquals(three.trace.legs[1], pulled.trace.legs[2])
        assertEquals(1, pulled.selected)
    }

    @Test
    fun `nothing touches a locked leg or its ends`() {
        val locked = three.toggleLock(0)

        assertSame(locked, locked.insert(0, NOTRE_DAME))
        assertSame(locked, locked.move(0, NOTRE_DAME))
        assertSame(locked, locked.remove(1))
        assertFalse(locked.canReorder)
        assertSame(locked, locked.round(Loop(TOWER, 1_000.0, 0.0), listOf(ARCH)))
        assertEquals(NOTRE_DAME, locked.move(2, NOTRE_DAME).trace.points[2])
        assertEquals(three.trace, locked.toggleLock(0).trace)
    }

    @Test
    fun `a leg still waiting for its road is not locked`() {
        val waiting = Drawing().add(TOWER).add(ARCH)
        assertSame(waiting, waiting.toggleLock(0))
    }

    @Test
    fun `a line drawn by hand goes on from the last point and is kept as drawn`() {
        val hand = drawn(TOWER).addByHand(listOf(ARCH, ARCH, LOUVRE))

        assertEquals(listOf(TOWER, LOUVRE), hand.trace.points)
        assertEquals(listOf(TOWER, ARCH, LOUVRE), hand.trace.line())
        assertNull(hand.pending())
        assertEquals(listOf(TOWER, ARCH), Drawing().addByHand(listOf(TOWER, ARCH)).trace.points)
        assertEquals(Drawing(), Drawing().addByHand(listOf(TOWER)))
    }

    @Test
    fun `a marked end that a longer route goes past is not one stop too many`() {
        val points = List(MAX_STOPS + 2) { Point(48.85 + it * 0.001, 2.35) }
        // The end first: with every stop on the way marked it could not be.
        val full =
            points.indices
                .drop(1)
                .reversed()
                .fold(drawn(*points.toTypedArray())) { drawing, index -> drawing.toggleStop(index) }
        val (added, byHand) = full.add(LOUVRE) to full.addByHand(listOf(LOUVRE))

        for (longer in listOf(added, byHand)) {
            val between =
                longer.trace.spots
                    .drop(1)
                    .dropLast(1)
            assertEquals(List(MAX_STOPS) { true } + false, between.map { it.stop })
        }
        // The other end goes inside when the route is begun from somewhere else.
        val marked = drawn(*points.toTypedArray()).toggleStop(0)
        val fromStart =
            points.indices
                .drop(1)
                .dropLast(1)
                .fold(marked) { drawing, index -> drawing.toggleStop(index) }
        val joined = fromStart.joined(Spot(TOWER), join = null).trace.spots
        assertEquals(listOf(false) + List(MAX_STOPS) { true }, joined.drop(1).dropLast(1).map { it.stop })
        // Also when one of the stops is where the route began.
        val twice = points.toList().dropLast(2) + points.first() + points.last()
        val round =
            twice.indices
                .drop(1)
                .dropLast(1)
                .fold(drawn(*twice.toTypedArray()).toggleStop(0), Drawing::toggleStop)
        val again = round.joined(Spot(TOWER), join = null).trace.spots
        assertEquals(listOf(false) + List(MAX_STOPS) { true }, again.drop(1).dropLast(1).map { it.stop })
    }

    @Test
    fun `redo brings back what undo took, until something else is changed`() {
        val undone = three.undo()

        assertEquals(three.trace, undone.redo().trace)
        assertFalse(undone.add(NOTRE_DAME).canRedo)
    }

    @Test
    fun `another order keeps the legs that still join the same points`() {
        val four = three.add(NOTRE_DAME)
        val turned = four.reordered(listOf(2, 3, 0, 1))

        assertEquals(listOf(LOUVRE, NOTRE_DAME, TOWER, ARCH), turned.trace.points)
        assertEquals(listOf(four.trace.legs[2], four.trace.legs[0]), listOf(turned.trace.legs[0], turned.trace.legs[2]))
        assertSame(four, four.reordered(listOf(0, 0, 1, 2)))
    }

    @Test
    fun `a point moved in the list stays selected, and none goes past an end`() {
        val shifted = three.shifted(0, 1)

        assertEquals(listOf(ARCH, TOWER, LOUVRE), shifted.trace.points)
        assertEquals(1, shifted.selected)
        assertSame(three, three.shifted(2, 1))
    }

    @Test
    fun `the way back closes the route once`() {
        val back = three.returned()

        assertTrue(back.trace.closed)
        assertSame(back, back.returned())
        assertEquals(three.trace, back.undo().trace)
        assertEquals(three.undo().trace, three.returned(oneStep = true).undo().trace)
    }

    @Test
    fun `a round trip takes the place of what was drawn and undo brings that back`() {
        val loop = Loop(TOWER, 5_000.0, 90.0)
        val round = three.round(loop, listOf(ARCH, LOUVRE))

        assertEquals(listOf(TOWER, ARCH, LOUVRE, TOWER), round.trace.points)
        assertEquals(loop, round.loop)
        assertNull(round.add(NOTRE_DAME).loop)
        assertEquals(three.trace, round.undo().trace)
    }

    @Test
    fun `a stop goes after the point selected, or to the end`() {
        val after = three.select(0).addStop(NOTRE_DAME, "Cathedral")

        assertEquals(Spot(NOTRE_DAME, "Cathedral", stop = true), after.trace.spots[1])
        assertEquals(
            NOTRE_DAME,
            three
                .addStop(NOTRE_DAME, null)
                .trace.points
                .last(),
        )
    }

    @Test
    fun `a finger is on the nearest leg within reach`() {
        val beside = Point((TOWER.lat + ARCH.lat) / 2, 2.2948)

        assertEquals(0, three.trace.legNear(beside, 50.0))
        assertNull(three.trace.legNear(NOTRE_DAME, 50.0))
    }

    @Test
    fun `a plan opens as the drawing it was saved from`() {
        val drawing =
            three
                .addStop(NOTRE_DAME, "Cathedral")
                .add(TOWER)
                .addByHand(listOf(LOUVRE, ARCH))
                .toggleLock(0)
        val opened = drawing.trace.toPlan("Paris").toDrawing()

        assertEquals(drawing.trace.spots, opened.trace.spots)
        assertEquals(drawing.trace.line(), opened.trace.line())
        assertEquals(drawing.trace.legs.map { it.locked }, opened.trace.legs.map { it.locked })
        assertNull(opened.pending())
        assertEquals(opened.trace.legs.size, opened.nextLeg)
    }

    @Test
    fun `a plan keeps how long each leg along the roads takes`() {
        val asked = Drawing().add(TOWER).add(ARCH)
        val drawing = asked.solved(checkNotNull(asked.pending()).id, listOf(TOWER, ARCH), seconds = 240.0)

        val plan = drawing.trace.toPlan("Paris")
        assertEquals(listOf(240.0), plan.legs.map { it.timeS })
        assertEquals(plan, plan.toDrawing().trace.toPlan("Paris"))
    }

    @Test
    fun `a line someone else drew cannot be changed until it is freed`() {
        val line = listOf(TOWER, ARCH, LOUVRE)
        val on = checkNotNull(drawingOn(line))

        assertEquals(line, on.trace.line())
        assertSame(on, on.move(0, NOTRE_DAME))
        assertEquals(
            line,
            on
                .add(NOTRE_DAME)
                .trace
                .line()
                .take(3),
        )
        assertNull(drawingOn(listOf(TOWER)))
    }

    @Test
    fun `the stretches of a drive stay as they were seen with a road to find between them`() {
        val drawing = drawingOfParts(listOf(listOf(TOWER, ARCH), listOf(LOUVRE, NOTRE_DAME)))

        assertEquals(listOf(TOWER, ARCH, LOUVRE, NOTRE_DAME), drawing.trace.points)
        assertEquals(ARCH to LOUVRE, drawing.pending()?.let { it.from to it.to })
        assertEquals(listOf(true, false, true), drawing.trace.legs.map { it is DrawnLeg.ByHand })
    }

    @Test
    fun `a tool that cannot be used says why`() {
        val one = Drawing().add(Point(0.0, 0.0))
        val two = one.add(Point(0.0, 0.1))

        assertEquals(ToolWait.MorePoints, one.waitOf(DrawTool.Return))
        assertEquals(ToolWait.ThirdPoint, two.waitOf(DrawTool.Order))
        assertEquals(ToolWait.Roads, two.waitOf(DrawTool.Join))
        assertEquals(null, two.waitOf(DrawTool.Return))
        assertEquals(ToolWait.Closed, two.returned().waitOf(DrawTool.Return))
    }

    @Test
    fun `a round trip that cannot be made is told until the next change`() {
        val drawing = Drawing().add(Point(0.0, 0.0))
        val tooMany = List(MAX_DRAWN_POINTS) { Point(0.0, it / 100.0) }

        val failed = drawing.goRound(Loop(Point(0.0, 0.0), 1_000.0, 0.0)) { tooMany }

        assertEquals(true, failed.loopFailed)
        assertEquals(drawing.trace, failed.trace)
        assertEquals(false, failed.add(Point(0.0, 0.1)).loopFailed)
    }
}
