package app.drawnway

import android.util.Log
import app.drawnway.core.CoreException
import app.drawnway.core.OwnToll
import app.drawnway.core.Point
import app.drawnway.core.Tolls
import app.drawnway.core.tollsAlong
import app.drawnway.core.tollsQuery
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.time.DateTimeException
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Currency
import java.util.Locale

private const val TAG = "RouteTolls"

/** Asks the map service for the toll points of a line and adds up the prices it has. */
internal fun tollsOf(
    ask: suspend (String) -> ByteArray?,
    compute: CoroutineDispatcher,
    paid: () -> List<OwnToll>,
): suspend (List<Point>) -> Tolls? =
    { line ->
        try {
            ask(withContext(compute) { tollsQuery(line) })?.let { withContext(compute) { tollsAlong(line, it.direct(), paid()) } }
        } catch (e: CoreException) {
            Log.w(TAG, "No tolls can be told (${e.javaClass.simpleName})")
            null
        }
    }

/** An amount as it is written in [locale]. The map can name a currency the device does not know. */
internal fun moneyText(
    amount: Double,
    currency: String,
    locale: Locale,
): String =
    try {
        NumberFormat.getCurrencyInstance(locale).apply { this.currency = Currency.getInstance(currency) }.format(amount)
    } catch (_: IllegalArgumentException) {
        "${NumberFormat.getNumberInstance(locale).format(amount)} $currency"
    }

/** The month [asOf], such as `2026-03`, written by [pattern]. */
internal fun monthText(
    asOf: String,
    pattern: String,
    locale: Locale,
): String? =
    try {
        DateTimeFormatter.ofPattern(pattern, locale).format(YearMonth.parse(asOf))
    } catch (_: DateTimeException) {
        null
    }
