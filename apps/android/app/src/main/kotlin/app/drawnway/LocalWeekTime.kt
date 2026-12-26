package app.drawnway

import java.time.Instant
import java.time.ZoneId

private const val MINUTES_PER_HOUR = 60
private const val SECONDS_PER_MINUTE = 60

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

/** A moment and what the clock of the phone is ahead of UTC then, for the hours of the roads. */
internal data class LocalMoment(
    val unixMs: Long,
    val utcOffsetMin: Short,
)

internal fun localMoment(
    millis: Long,
    zone: ZoneId,
): LocalMoment {
    val offset = zone.rules.getOffset(Instant.ofEpochMilli(millis))
    return LocalMoment(millis, (offset.totalSeconds / SECONDS_PER_MINUTE).toShort())
}
