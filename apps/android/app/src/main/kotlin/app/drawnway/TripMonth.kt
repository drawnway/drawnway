package app.drawnway

import java.math.BigDecimal
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

/** The trips that ended in one month of the calendar, summed. */
internal data class TripMonth(
    val month: YearMonth,
    val trips: Int,
    val meters: Double,
    val seconds: Double,
    /** By the price of the day of each trip. Null when none of them had one. */
    val cost: BigDecimal?,
)

/** The months with trips, the latest first and no more than [most]. */
internal fun tripMonths(
    trips: List<TripEntry>,
    zone: ZoneId,
    most: Int,
): List<TripMonth> =
    trips
        .groupBy { YearMonth.from(Instant.ofEpochMilli(it.endedAtMillis).atZone(zone)) }
        .toSortedMap(compareByDescending { it })
        .entries
        .take(most)
        .map { (month, driven) ->
            TripMonth(month, driven.size, driven.sumOf { it.distanceM }, driven.sumOf { it.durationS }, totalCost(driven))
        }
