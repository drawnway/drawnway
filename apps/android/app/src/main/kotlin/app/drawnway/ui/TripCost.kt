package app.drawnway.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.SHARED_TRIPS_NAME
import app.drawnway.TripEntry
import app.drawnway.UnitSystem
import app.drawnway.costPerKmOf
import app.drawnway.costText
import app.drawnway.totalCost
import app.drawnway.totalOverLimit

/** The price of a distance, what the trips cost, the time over the speed, and the table as a file. */
@Composable
internal fun TripCostSection(
    trips: List<TripEntry>,
    preferences: Preferences,
    units: UnitSystem,
    change: ((Preferences) -> Preferences) -> Unit,
    onSave: (Uri) -> Unit,
) {
    var typing by rememberSaveable { mutableStateOf(false) }
    val label = stringResource(if (units == UnitSystem.Imperial) R.string.trip_cost_per_mile else R.string.trip_cost_per_km)
    totalOverLimit(trips)?.let { TripLine(stringResource(R.string.trip_over_speed, rememberElapsedText(it)), null) }
    totalCost(trips)?.let { TripLine(stringResource(R.string.trip_cost_total, it.toPlainString()), null) }
    val price = preferences.tripCostPerKmMicros?.let { costText(it, units) }
    MenuRow(listOfNotNull(label, price).joinToString(" · "), onClick = { typing = true })
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri -> uri?.let(onSave) }
    if (trips.isNotEmpty()) MenuRow(stringResource(R.string.trips_save_file), onClick = { save.launch(SHARED_TRIPS_NAME) })
    if (typing) {
        CostDialog(label, price.orEmpty(), onDismiss = { typing = false }) { typed ->
            typing = false
            // Emptied, the log stops. Text that is no price leaves the one there was.
            val next = if (typed.isBlank()) null else costPerKmOf(typed, units) ?: preferences.tripCostPerKmMicros
            change { it.copy(tripCostPerKmMicros = next) }
        }
    }
}

@Composable
private fun CostDialog(
    label: String,
    current: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var typed by rememberSaveable { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(label) },
        text = {
            OutlinedTextField(
                value = typed,
                onValueChange = { typed = it },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
        },
        confirmButton = { TextButton(onClick = { onSave(typed) }) { Text(stringResource(R.string.planned_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
