package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.drawnway.R

/** Each kind of data the app touches, and where it goes. One line for each, none left out. */
private val FLOWS =
    listOf(
        R.string.privacy_none,
        R.string.privacy_position,
        R.string.privacy_map,
        R.string.privacy_search,
        R.string.privacy_roadside,
        R.string.privacy_limits,
        R.string.privacy_voice,
        R.string.privacy_recording,
        R.string.privacy_avoided,
        R.string.privacy_files,
        R.string.privacy_tracker,
        R.string.privacy_plate,
        R.string.privacy_nearby,
        R.string.privacy_route_check,
        R.string.privacy_drawing,
        R.string.privacy_note,
    )

/** Says what happens to the driver's data, and clears the trips kept on the device. */
@Composable
internal fun PrivacyDialog(
    hasTrips: Boolean,
    onClearTrips: () -> Unit,
    onDismiss: () -> Unit,
) {
    var clearing by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.privacy)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                for (flow in FLOWS) Text(stringResource(flow))
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
        dismissButton = {
            if (hasTrips) TextButton(onClick = { clearing = true }) { Text(stringResource(R.string.trips_clear)) }
        },
    )
    if (clearing) {
        AlertDialog(
            onDismissRequest = { clearing = false },
            title = { Text(stringResource(R.string.trips_clear_title)) },
            confirmButton = {
                TextButton(onClick = {
                    clearing = false
                    onClearTrips()
                }) { Text(stringResource(R.string.trips_clear)) }
            },
            dismissButton = { TextButton(onClick = { clearing = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
