package app.drawnway.ui

import app.drawnway.TripEntry
import org.junit.Assert.assertEquals
import org.junit.Test

class TripsTest {
    private val day = 86_400_000L
    private val now = 400 * day

    private fun trip(daysAgo: Int) = TripEntry(now - daysAgo * day, distanceM = 1_000.0, durationS = 120.0, arrived = true, name = null)

    @Test
    fun theHistoryIsSummedOverTheLastWeekAndMonth() {
        val trips = listOf(trip(0), trip(3), trip(10), trip(40))
        assertEquals(TripSum(2, 2_000.0, 240.0), drivenIn(trips, now, 7))
        assertEquals(TripSum(3, 3_000.0, 360.0), drivenIn(trips, now, 30))
        assertEquals(listOf(7, 30), sumsToShow(trips, now).map { it.first })
    }

    @Test
    fun aStretchThatSaysNothingNewHasNoLine() {
        // Every trip of the month is of this week: the month would repeat the week.
        assertEquals(listOf(7), sumsToShow(listOf(trip(1), trip(2)), now).map { it.first })
        // Nothing this week, so only the month speaks, and with only old trips nothing does.
        assertEquals(listOf(30), sumsToShow(listOf(trip(12)), now).map { it.first })
        assertEquals(emptyList<Int>(), sumsToShow(listOf(trip(90)), now).map { it.first })
        // A trip dated after now, as when the clock was set back, is still a recent one.
        assertEquals(1, drivenIn(listOf(trip(-1)), now, 7).trips)
    }
}
