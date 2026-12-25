package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.math.BigDecimal
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

class TripMonthTest {
    private val saoPaulo = ZoneId.of("America/Sao_Paulo")

    private fun trip(
        ended: String,
        micros: Long? = null,
    ) = TripEntry(Instant.parse(ended).toEpochMilli(), 10_000.0, 600.0, arrived = true, name = null, costPerKmMicros = micros)

    @Test
    fun aTripCountsInTheMonthOfItsOwnClock() {
        // Still November 30 in Sao Paulo.
        val months = tripMonths(listOf(trip("2026-12-01T01:00:00Z"), trip("2026-12-01T12:00:00Z", 500_000)), saoPaulo, most = 3)

        assertEquals(listOf(YearMonth.of(2026, 12), YearMonth.of(2026, 11)), months.map { it.month })
        assertEquals(BigDecimal("5.00"), months[0].cost)
        assertNull(months[1].cost)
    }

    @Test
    fun theLatestMonthsAreSummedAndTheOldOnesLeftOut() {
        val trips = listOf("2026-12-02", "2026-12-20", "2026-10-05", "2026-01-05").map { trip("${it}T12:00:00Z") }
        val months = tripMonths(trips, saoPaulo, most = 2)

        assertEquals(listOf(2, 1), months.map { it.trips })
        assertEquals(20_000.0, months[0].meters, 0.0)
        assertEquals(1_200.0, months[0].seconds, 0.0)
        assertEquals(emptyList<TripMonth>(), tripMonths(emptyList(), saoPaulo, most = 2))
    }
}
