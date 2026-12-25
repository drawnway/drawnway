package app.drawnway.ui

import android.net.Uri
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.SHARED_TRIPS_NAME
import app.drawnway.TripEntry
import app.drawnway.totalCost
import app.drawnway.totalOverLimit
import app.drawnway.tripMonths
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private const val MONTHS_SHOWN = 3

/** The last months in numbers: trips, distance, time and, with a price typed, the cost. */
@Composable
private fun TripMonths(trips: List<TripEntry>) {
    val locale = LocalResources.current.configuration.locales[0]
    val written = remember(locale) { DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, "yMMMM"), locale) }
    for (month in remember(trips) { tripMonths(trips, ZoneId.systemDefault(), MONTHS_SHOWN) }) {
        val driven = pluralStringResource(R.plurals.trips_total, month.trips, month.trips, rememberDistanceText(month.meters))
        val cost = month.cost?.let { stringResource(R.string.trip_cost_total, it.toPlainString()) }
        TripLine(written.format(month.month), listOfNotNull(driven, rememberElapsedText(month.seconds), cost).joinToString(" · "))
    }
}

/** The price of a distance, what the trips cost, the time over the speed, and the table as a file. */
@Composable
internal fun TripCostSection(
    trips: List<TripEntry>,
    preferences: Preferences,
    change: ((Preferences) -> Preferences) -> Unit,
    onSave: (Uri) -> Unit,
) {
    totalOverLimit(trips)?.let { TripLine(stringResource(R.string.trip_over_speed, rememberElapsedText(it)), null) }
    totalCost(trips)?.let { TripLine(stringResource(R.string.trip_cost_total, it.toPlainString()), null) }
    TripMonths(trips)
    KilometerCost(MoneyActions(preferences, change))
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri -> uri?.let(onSave) }
    if (trips.isNotEmpty()) MenuRow(stringResource(R.string.trips_save_file), onClick = { save.launch(SHARED_TRIPS_NAME) })
}
