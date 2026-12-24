package app.drawnway.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.SHARED_TRIPS_NAME
import app.drawnway.TripEntry
import app.drawnway.totalCost
import app.drawnway.totalOverLimit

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
    KilometerCost(MoneyActions(preferences, change))
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri -> uri?.let(onSave) }
    if (trips.isNotEmpty()) MenuRow(stringResource(R.string.trips_save_file), onClick = { save.launch(SHARED_TRIPS_NAME) })
}
