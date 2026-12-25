package app.drawnway

import android.net.Uri
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import app.drawnway.core.TripTotals
import kotlinx.coroutines.launch
import java.io.IOException
import java.io.OutputStream
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.ZoneId
import java.util.Locale

private const val TAG = "TripStats"

/** Millionths in one unit of money, so a price per mile is not lost when kept per kilometer. */
private const val SECONDS_PER_MINUTE = 60.0
private const val MICRO_DIGITS = 6
private const val COST_DIGITS = 2
private const val METERS_PER_KM_DIGITS = 3
private const val MAX_TYPED = 12
private const val KM_IN_A_MILE = "1.609344"

/** A price per kilometer that can be kept: more than nothing and no more than a thousand. */
internal val COST_PER_KM_MICROS = 1L..1_000_000_000L

/** The line of the history for a trip that ended, with what the choices of the driver add to it. */
internal fun tripEntryOf(
    totals: TripTotals,
    name: String?,
    preferences: Preferences,
    endedAtMillis: Long,
): TripEntry =
    TripEntry(
        endedAtMillis = endedAtMillis,
        distanceM = totals.distanceM,
        durationS = totals.durationS,
        arrived = totals.arrived,
        name = name,
        // With no limit to hold it against the core counts nothing, which is not the same as never over.
        // The signs of a road may be on no map, so with them alone only time over one is told.
        overLimitS = totals.overLimitS.takeIf { preferences.speedAlertKph != null || (preferences.warnsOfSigns && it > 0) },
        costPerKmMicros = preferences.tripCostPerKmMicros,
    )

/** What a trip cost, by the price of its day. Null when none was typed then. */
internal fun tripCost(trip: TripEntry): BigDecimal? =
    trip.costPerKmMicros?.let { micros ->
        BigDecimal
            .valueOf(micros, MICRO_DIGITS)
            .multiply(BigDecimal.valueOf(trip.distanceM))
            .movePointLeft(METERS_PER_KM_DIGITS)
            .setScale(COST_DIGITS, RoundingMode.HALF_UP)
    }

/** The cost of all the trips that have one, and null when none has. */
internal fun totalCost(trips: List<TripEntry>): BigDecimal? = trips.mapNotNull(::tripCost).reduceOrNull(BigDecimal::add)

/** The seconds over the chosen speed of the trips that counted them, and null when none did. */
internal fun totalOverLimit(trips: List<TripEntry>): Double? = trips.mapNotNull { it.overLimitS }.takeIf { it.isNotEmpty() }?.sum()

/** A price typed per kilometer, or per mile, as it is kept. Null for text that is not one. */
internal fun costPerKmOf(
    typed: String,
    units: UnitSystem,
): Long? {
    val text = typed.trim().replace(',', '.')
    val plain = text.length <= MAX_TYPED && text.all { it in '0'..'9' || it == '.' }
    val value = text.takeIf { plain }?.toBigDecimalOrNull() ?: return null
    val perKm = if (units == UnitSystem.Imperial) value.divide(BigDecimal(KM_IN_A_MILE), MICRO_DIGITS, RoundingMode.HALF_UP) else value
    return perKm
        .movePointRight(MICRO_DIGITS)
        .setScale(0, RoundingMode.HALF_UP)
        .toLong()
        .takeIf { it in COST_PER_KM_MICROS }
}

/** The kept price per kilometer as the driver reads it, per mile in imperial units. */
internal fun costText(
    micros: Long,
    units: UnitSystem,
): String {
    val perKm = BigDecimal.valueOf(micros, MICRO_DIGITS)
    val shown = if (units == UnitSystem.Imperial) perKm.multiply(BigDecimal(KM_IN_A_MILE)) else perKm
    return shown.setScale(COST_DIGITS, RoundingMode.HALF_UP).toPlainString()
}

/** The minutes over the chosen speed as the table has them, empty when they were not counted. */
internal fun overMinutes(trip: TripEntry): String =
    trip.overLimitS?.let { String.format(Locale.ROOT, "%.1f", it / SECONDS_PER_MINUTE) }.orEmpty()

/** Writes the trip history to the file the driver picked. */
internal fun saveTrips(
    activity: ComponentActivity,
    session: DriveSession,
    uri: Uri,
) {
    activity.lifecycleScope.launch {
        val open = { activity.contentResolver.openOutputStream(uri, "wt") }
        if (!session.history.saveCsv(open, ZoneId.systemDefault())) session.startFailed(Problem.Other)
    }
}

/** Writes a table to a file of another app. False when it cannot be written. */
internal fun writeCsv(
    open: () -> OutputStream?,
    text: String,
    report: (String) -> Unit = { Log.w(TAG, it) },
): Boolean =
    try {
        open()?.use { it.write(text.encodeToByteArray()) } != null
    } catch (e: IOException) {
        report("The table could not be written (${e.javaClass.simpleName})")
        false
    } catch (e: SecurityException) {
        report("The picked file refused the table (${e.javaClass.simpleName})")
        false
    }
