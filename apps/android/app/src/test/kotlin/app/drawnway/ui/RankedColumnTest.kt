package app.drawnway.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class RankedColumnTest {
    private val ranks = listOf(MapRank.Turn, MapRank.Gps, MapRank.WayBack, MapRank.Alert, MapRank.Nearby)

    private fun shown(
        heights: List<Int>,
        room: Int,
    ) = fitting(heights, ranks, room, gap = 10).sorted()

    @Test
    fun `one notice shows at a time, the one that matters most`() {
        assertEquals(listOf(0, 1, 4), shown(listOf(100, 50, 50, 50, 50), room = 900))
    }

    @Test
    fun `the next notice takes the place of one that is gone`() {
        assertEquals(listOf(0, 3, 4), shown(listOf(100, 0, 50, 50, 50), room = 900))
        assertEquals(listOf(0, 2, 4), shown(listOf(100, 0, 50, 0, 50), room = 900))
    }

    @Test
    fun `the least needed waits when the room is short`() {
        assertEquals(listOf(0, 1, 4), shown(listOf(100, 50, 50, 50, 50), room = 220))
        assertEquals(listOf(0, 1), shown(listOf(100, 50, 50, 50, 50), room = 219))
    }

    @Test
    fun `the turn shows whatever the room`() {
        assertEquals(listOf(0), shown(listOf(100, 50, 50, 50, 50), room = 20))
    }

    @Test
    fun `what shows nothing takes no room`() {
        assertEquals(listOf(0, 4), shown(listOf(100, 0, 0, 0, 50), room = 160))
        assertEquals(emptyList<Int>(), shown(listOf(0, 0, 0, 0, 0), room = 160))
    }

    @Test
    fun `the place the driver picked comes before the chips`() {
        val picked = listOf(MapRank.Nearby, MapRank.Picked)
        assertEquals(setOf(1), fitting(listOf(100, 96), picked, room = 150, gap = 10))
    }
}
