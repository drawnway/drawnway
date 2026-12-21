package app.drawnway.ui

import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt

private const val METERS_PER_KILOMETER = 1000
private const val NEAR_LIMIT_M = 95.0
private const val NEAR_STEP_M = 10
private const val FAR_STEP_M = 50
private const val TINY_LIMIT_M = 5.0
private const val KILOMETER_FROM_M = 975.0
private const val TENTH_KM_LIMIT_M = 100_000.0
private const val TENTH_KM_M = 100

/** The longest route the core accepts, so no real distance is cut short. */
private const val MAX_KM = 100_000

/**
 * The distance as the screen shows it, in whole meters: steps of 10 below 95 m, steps of 50
 * up to a kilometer, then tenths of a kilometer, then whole kilometers from 100 km.
 *
 * Two distances with the same result read the same, so a caller can keep the formatted text
 * until this value changes instead of formatting on every GPS fix.
 */
internal fun roundDistance(meters: Double): Int {
    val safe = if (meters.isFinite()) meters.coerceAtLeast(0.0) else 0.0
    // From here the 50 m steps would round to 1000 m, so the unit changes first: 980 m reads
    // "1 km" and never "1,000 m". Checking the distance and not the rounded value also keeps a
    // huge distance from overflowing the rounding.
    if (safe >= KILOMETER_FROM_M) {
        return if (safe < TENTH_KM_LIMIT_M) {
            (safe / TENTH_KM_M).roundToInt() * TENTH_KM_M
        } else {
            (safe / METERS_PER_KILOMETER).roundToInt().coerceAtMost(MAX_KM) * METERS_PER_KILOMETER
        }
    }
    val step = if (safe < NEAR_LIMIT_M) NEAR_STEP_M else FAR_STEP_M
    return ((safe / step).roundToInt() * step).coerceAtLeast(if (safe < TINY_LIMIT_M) 0 else step)
}

/**
 * Writes a value from [roundDistance]: "300 m", "1.5 km" or "1,5 km" by locale. The locale is
 * always the one the screen shows: the process default follows the device, not the app language.
 */
internal fun formatRounded(
    rounded: Int,
    locale: Locale,
): String {
    if (rounded < METERS_PER_KILOMETER) {
        return "${NumberFormat.getIntegerInstance(locale).format(rounded)} m"
    }
    val format =
        NumberFormat.getNumberInstance(locale).apply {
            maximumFractionDigits = 1
            minimumFractionDigits = 0
        }
    return "${format.format(rounded.toDouble() / METERS_PER_KILOMETER)} km"
}

/** A distance as it is shown on screen: "300 m", "1.5 km" or "1,5 km" by locale. */
fun formatDistance(
    meters: Double,
    locale: Locale,
): String = formatRounded(roundDistance(meters), locale)
