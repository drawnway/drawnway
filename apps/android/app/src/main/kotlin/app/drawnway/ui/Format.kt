package app.drawnway.ui

import androidx.compose.runtime.staticCompositionLocalOf
import app.drawnway.UnitSystem
import app.drawnway.core.DistanceUnit
import app.drawnway.core.ShownDistance
import app.drawnway.core.Units
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import app.drawnway.core.shownDistance as coreShownDistance

/** The units the screen writes distances in, set once at the top of the screen. */
val LocalUnits = staticCompositionLocalOf { UnitSystem.Metric }

/**
 * The distance as the screen shows it. The core rounds it, with the rule the voice uses, so the
 * banner and the spoken prompt never disagree.
 *
 * Two distances with the same result read the same, so a caller can keep the formatted text
 * until this value changes instead of formatting on every GPS fix.
 */
internal fun shownDistance(
    meters: Double,
    units: UnitSystem,
): ShownDistance =
    try {
        coreShownDistance(meters, if (units == UnitSystem.Imperial) Units.IMPERIAL else Units.METRIC)
    } catch (_: LinkageError) {
        // The core's library is missing. The session reports that; the screen must still draw.
        ShownDistance(amount = meters.coerceAtLeast(0.0), decimals = 0u, unit = DistanceUnit.METERS)
    }

/**
 * Writes a rounded distance: "300 m", "1.5 km" or "1,5 km" by locale. The locale is always the
 * one the screen shows: the process default follows the device, not the app language.
 */
internal fun formatShown(
    shown: ShownDistance,
    locale: Locale,
): String {
    val decimals = shown.decimals.toInt()
    val format =
        NumberFormat.getNumberInstance(locale).apply {
            maximumFractionDigits = decimals
            // A whole value drops the zero: "1 km", not "1.0 km".
            minimumFractionDigits = 0
        }
    val unit =
        when (shown.unit) {
            DistanceUnit.METERS -> "m"
            DistanceUnit.KILOMETERS -> "km"
            DistanceUnit.FEET -> "ft"
            DistanceUnit.MILES -> "mi"
        }
    return "${format.format(shown.amount)} $unit"
}

private const val PROFILE_NAME_MAX = 40

/** The name cut to fit, never in the middle of a character made of two code units, like an emoji. */
internal fun shortName(name: String): String? {
    val trimmed = name.trim()
    val cut =
        if (trimmed.length > PROFILE_NAME_MAX &&
            trimmed[PROFILE_NAME_MAX - 1].isHighSurrogate()
        ) {
            PROFILE_NAME_MAX - 1
        } else {
            PROFILE_NAME_MAX
        }
    return trimmed.take(cut).trim().ifEmpty { null }
}

private const val SECONDS_PER_MINUTE = 60
private const val MINUTES_PER_HOUR = 60
private const val MILES_PER_KM = 0.621371

/** A length of time as the screen shows it: whole minutes, rounded up so it never promises too little. */
internal data class ShownDuration(
    val hours: Int,
    val minutes: Int,
)

internal fun shownDuration(seconds: Double): ShownDuration {
    val minutes = if (seconds.isFinite()) ceil(seconds.coerceAtLeast(0.0) / SECONDS_PER_MINUTE).toInt() else 0
    return ShownDuration(minutes / MINUTES_PER_HOUR, minutes % MINUTES_PER_HOUR)
}

/**
 * A length of time that has passed, as the screen shows it: never more than it was, where the
 * time still to drive is rounded up. Under a minute it is told in [seconds].
 */
internal data class ShownElapsed(
    val hours: Int,
    val minutes: Int,
    val seconds: Int,
)

internal fun shownElapsed(seconds: Double): ShownElapsed {
    val whole = if (seconds.isFinite()) seconds.coerceAtLeast(0.0).toLong() else 0L
    val minutes = whole / SECONDS_PER_MINUTE.toLong()
    return ShownElapsed(
        hours = (minutes / MINUTES_PER_HOUR).toInt(),
        minutes = (minutes % MINUTES_PER_HOUR).toInt(),
        seconds = (whole % SECONDS_PER_MINUTE.toLong()).toInt(),
    )
}

/** How much of a route of [lengthM] is behind the driver, from 0 to 1. */
internal fun tripShare(
    lengthM: Double,
    remainingM: Double,
): Float = if (lengthM > 0.0 && remainingM.isFinite()) (1.0 - remainingM / lengthM).coerceIn(0.0, 1.0).toFloat() else 0f

/** The speed as a whole number in the driver's units. */
internal fun shownSpeed(
    kph: Double,
    units: UnitSystem,
): Int = (if (units == UnitSystem.Imperial) kph * MILES_PER_KM else kph).coerceAtLeast(0.0).roundToInt()

internal fun speedUnit(units: UnitSystem): String = if (units == UnitSystem.Imperial) "mph" else "km/h"

/** The minute of the day a trip ends, counted from 1970, when [timeLeftSeconds] are left at [nowMillis]. */
internal fun arrivalMinute(
    nowMillis: Long,
    timeLeftSeconds: Double,
): Long {
    // Added before anything is cut: two parts of a second can make a minute.
    val left = if (timeLeftSeconds.isFinite()) timeLeftSeconds.coerceAtLeast(0.0) else 0.0
    return floor((nowMillis.toDouble() / MILLIS_PER_SECOND + left) / SECONDS_PER_MINUTE).toLong()
}

private const val MILLIS_PER_SECOND = 1_000L

/**
 * A time of day written with [pattern], which the caller asks the system for: it knows that a
 * 12 hour clock reads "2:05 PM" in English and puts the day period first in Chinese.
 */
internal fun formatClock(
    minute: Long,
    zone: ZoneId,
    locale: Locale,
    pattern: String,
): String = DateTimeFormatter.ofPattern(pattern, locale).format(Instant.ofEpochSecond(minute * SECONDS_PER_MINUTE).atZone(zone))

/** The text in one piece: it is not broken between a number and its unit. */
internal fun String.unbroken(): String = replace(' ', '\u00a0')
