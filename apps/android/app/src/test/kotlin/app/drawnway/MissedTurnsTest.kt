package app.drawnway

import app.drawnway.core.Point
import org.junit.Assert.assertEquals
import org.junit.Test

class MissedTurnsTest {
    private val museum = Point(-23.5614, -46.6559)
    private val park = Point(-23.5874, -46.6576)

    @Test
    fun `a turn missed again is kept once and moves to the front`() {
        val again = Point(museum.lat + 0.0001, museum.lng)

        assertEquals(listOf(again, park), withMissed(listOf(park, museum), again))
    }

    @Test
    fun `past the limit the oldest turn goes`() {
        val full = List(MISSED_TURNS_KEPT) { Point(it / 10.0, 0.0) }

        val kept = withMissed(full, museum)

        assertEquals(MISSED_TURNS_KEPT, kept.size)
        assertEquals(museum, kept.first())
        assertEquals(full[MISSED_TURNS_KEPT - 2], kept.last())
    }

    @Test
    fun `what is stored comes back, without the pieces that name no place`() {
        assertEquals(listOf(museum, park), decodeTurns(encodeTurns(listOf(museum, park))))
        assertEquals(listOf(park), decodeTurns("a,b;;95.0,0.0;${encodeTurns(listOf(park))}"))
        assertEquals(emptyList<Point>(), decodeTurns(null))
    }
}
