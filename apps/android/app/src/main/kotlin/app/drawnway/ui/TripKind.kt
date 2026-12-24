package app.drawnway.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.drawnway.R

/** What is unlike a plain trip on a route: a demo, or a drive that is being recorded. */
@Composable
internal fun TripKind(trip: TripView) {
    val text =
        when {
            trip.demo -> stringResource(R.string.demo_drive)
            trip.recording -> "● " + stringResource(R.string.recording)
            else -> return
        }
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
}
