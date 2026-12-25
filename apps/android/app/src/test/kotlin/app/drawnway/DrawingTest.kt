package app.drawnway

import app.drawnway.core.Point
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Public landmarks of Paris.
private val TOWER = Point(48.8584, 2.2945)
private val ARCH = Point(48.8738, 2.2950)
private val LOUVRE = Point(48.8606, 2.3376)
private val NOTRE_DAME = Point(48.8530, 2.3499)
private val PANTHEON = Point(48.8462, 2.3464)

class DrawingTest {
    /** Answers every leg with a road through a point half way. */
    private fun Drawing.answered(): Drawing {
        val leg = pending() ?: return this
        val half = Point((leg.from.lat + leg.to.lat) / 2, (leg.from.lng + leg.to.lng) / 2 + 0.001)
        return solved(leg.id, listOf(leg.from, half, leg.to)).answered()
    }

    private fun drawn(vararg points: Point): Drawing = points.fold(Drawing()) { drawing, point -> drawing.add(point) }.answered()

    @Test
    fun `the first point has no leg to ask for`() {
        assertNull(Drawing().add(TOWER).pending())
    }

    @Test
    fun `a point added asks only for the leg to it`() {
        val before = drawn(TOWER, ARCH)
        val after = before.add(LOUVRE)

        assertEquals(before.trace.legs, after.trace.legs.take(1))
        assertEquals(ARCH to LOUVRE, after.pending()?.let { it.from to it.to })
    }

    @Test
    fun `with roads off the leg is straight and nothing is asked`() {
        val drawing = Drawing(followRoads = false).add(TOWER).add(ARCH)

        assertNull(drawing.pending())
        assertEquals(listOf(TOWER, ARCH), drawing.trace.line())
    }

    @Test
    fun `a point moved replaces the two legs that touch it and no other`() {
        val before = drawn(TOWER, ARCH, LOUVRE, NOTRE_DAME, PANTHEON)
        val after = before.move(2, TOWER)
        val kept = after.trace.legs.filterIsInstance<DrawnLeg.Road>()

        assertEquals(listOf(before.trace.legs[0], before.trace.legs[3]), kept)
        assertEquals(2, after.trace.legs.count { it is DrawnLeg.Waiting })
        assertTrue(
            after.trace.legs
                .map { it.id }
                .toSet()
                .size == after.trace.legs.size,
        )
    }

    @Test
    fun `a middle point removed leaves one leg in the place of two`() {
        val before = drawn(TOWER, ARCH, LOUVRE, NOTRE_DAME)
        val after = before.remove(1)

        assertEquals(before.trace.legs[2], after.trace.legs[1])
        assertEquals(TOWER to LOUVRE, after.pending()?.let { it.from to it.to })
    }

    @Test
    fun `an end point removed asks for nothing`() {
        val drawing = drawn(TOWER, ARCH, LOUVRE)

        assertNull(drawing.remove(0).pending())
        assertNull(drawing.remove(2).pending())
        assertEquals(
            1,
            drawing
                .remove(2)
                .trace.legs.size,
        )
    }

    @Test
    fun `undo brings back the legs already answered`() {
        val before = drawn(TOWER, ARCH, LOUVRE)
        val after = before.move(1, NOTRE_DAME).answered().undo()

        assertEquals(before.trace, after.trace)
        assertNull(after.pending())
    }

    @Test
    fun `an answer that comes after the leg was taken back is there when undo returns it`() {
        val asked = Drawing().add(TOWER).add(ARCH)
        val leg = requireNotNull(asked.pending())
        val removed = asked.remove(1).solved(leg.id, listOf(TOWER, ARCH))

        assertFalse(removed.roadMissed)
        assertEquals(
            DrawnLeg.Road(leg.id, listOf(TOWER, ARCH)),
            removed
                .undo()
                .trace.legs
                .single(),
        )
    }

    @Test
    fun `a leg with no road is straight and said so`() {
        val asked = Drawing().add(TOWER).add(ARCH)
        val drawing = asked.solved(requireNotNull(asked.pending()).id, null)

        assertTrue(drawing.roadMissed)
        assertTrue(drawing.trace.legs.single() is DrawnLeg.Straight)
    }

    @Test
    fun `no more points than the limit`() {
        val full = (0..MAX_DRAWN_POINTS).fold(Drawing(followRoads = false)) { drawing, at -> drawing.add(Point(0.0, at / 1000.0)) }

        assertEquals(MAX_DRAWN_POINTS, full.trace.points.size)
        assertFalse(full.canAdd)
    }

    @Test
    fun `the buttons go round the points`() {
        val drawing = drawn(TOWER, ARCH, LOUVRE)

        assertEquals(0, drawing.selectNext(1).selected)
        assertEquals(2, drawing.selectNext(-1).selected)
        assertEquals(0, drawing.select(2).selectNext(1).selected)
        assertNull(Drawing().selectNext(1).selected)
    }

    @Test
    fun `the line joins the legs without writing a point twice`() {
        assertEquals(5, drawn(TOWER, ARCH, LOUVRE).trace.line().size)
    }

    @Test
    fun `the length is that of the line on the ground`() {
        // A degree of latitude is 111,195 m on the sphere used.
        assertEquals(111_195.0, lengthMeters(listOf(Point(0.0, 0.0), Point(1.0, 0.0))), 1.0)
    }

    @Test
    fun `the file is a plain GPX track with the name escaped`() {
        val expected =
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1" creator="Drawnway" xmlns="http://www.topografix.com/GPX/1/1">
            <trk><name>Tower &amp; &lt;Arch&gt;</name><trkseg>
            <trkpt lat="48.8584000" lon="2.2945000"/>
            <trkpt lat="48.8738000" lon="2.2950000"/>
            </trkseg></trk>
            </gpx>

            """.trimIndent()

        assertArrayEquals(expected.toByteArray(), drawnGpx("Tower & <Arch>", listOf(TOWER, ARCH)))
    }

    @Test
    fun aLegNobodyAnsweredForIsAskedForAgainAndOneWithNoRoadIsNot() {
        val two = Drawing().add(Point(0.0, 0.0)).add(Point(0.0, 0.1))
        val id =
            two.trace.legs
                .first()
                .id

        val silent = two.solved(id, null, unanswered = true)
        assertTrue(silent.unanswered)
        assertFalse(silent.roadMissed)
        assertTrue(silent.askedAgain().waiting)

        val none = two.solved(id, null)
        assertTrue(none.roadMissed)
        assertFalse(none.askedAgain().waiting)
    }
}
