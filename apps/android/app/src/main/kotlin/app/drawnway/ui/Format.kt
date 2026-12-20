package app.drawnway.ui

import java.text.NumberFormat
import java.util.Locale
import kotlin.math.roundToInt

/** A distance as it is shown on screen: "300 m", "1.5 km" or "1,5 km" by locale. */
fun formatDistance(meters: Double, locale: Locale = Locale.getDefault()): String {
    val safe = if (meters.isFinite()) meters.coerceAtLeast(0.0) else 0.0
    val step = if (safe < 95) 10 else 50
    val rounded = ((safe / step).roundToInt() * step).coerceAtLeast(if (safe < 5) 0 else step)
    // The unit follows the rounded value, so 980 m reads "1 km" and never "1,000 m".
    if (rounded < 1000) {
        return "${NumberFormat.getIntegerInstance(locale).format(rounded)} m"
    }
    val kilometers = safe / 1000
    val format = NumberFormat.getNumberInstance(locale).apply {
        maximumFractionDigits = if (kilometers < 100) 1 else 0
        minimumFractionDigits = 0
    }
    return "${format.format(kilometers)} km"
}
