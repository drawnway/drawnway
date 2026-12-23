package app.drawnway.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import app.drawnway.R

/** The privacy notice, with a way to clear the trips kept on the device. */
@Composable
internal fun PrivacyDialog(
    hasTrips: Boolean,
    onClearTrips: () -> Unit,
    onDismiss: () -> Unit,
) {
    var clearing by rememberSaveable { mutableStateOf(false) }
    LegalDialog(LegalText.Privacy, onDismiss) {
        if (hasTrips) TextButton(onClick = { clearing = true }) { Text(stringResource(R.string.trips_clear)) }
    }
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
