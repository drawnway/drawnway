package app.drawnway

import java.time.Instant
import java.time.ZoneId

private const val MINUTES_PER_HOUR = 60

/** A moment of the week where the phone is, as opening hours are told: Monday is zero. */
internal data class LocalWeekTime(
    val weekday: UByte,
    val minute: UShort,
)

internal fun localWeekTime(
    millis: Long,
    zone: ZoneId,
): LocalWeekTime {
    val local = Instant.ofEpochMilli(millis).atZone(zone)
    val minute = local.hour * MINUTES_PER_HOUR + local.minute
    return LocalWeekTime((local.dayOfWeek.value - 1).toUByte(), minute.toUShort())
}
