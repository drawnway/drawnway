package app.drawnway.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.res.stringResource
import app.drawnway.DriveSession
import app.drawnway.Phase
import app.drawnway.QuickStart
import app.drawnway.R

/**
 * What a tile asked for, one tap from starting. A trip under way drops the request, and one
 * made while a route is loading waits for it.
 */
@Composable
internal fun QuickStartDialog(
    asked: QuickStart?,
    phase: Phase,
    onDone: () -> Unit,
    onStart: (QuickStart) -> Unit,
) {
    if (asked == null) return
    LaunchedEffect(phase) { if (phase == Phase.Driving) onDone() }
    if (phase == Phase.Driving || phase == Phase.Loading) return
    val record = asked == QuickStart.Record
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(stringResource(if (record) R.string.record_route else R.string.just_drive)) },
        text = { Text(stringResource(if (record) R.string.quick_record_body else R.string.quick_drive_body)) },
        confirmButton = {
            TextButton(
                onClick = {
                    onDone()
                    onStart(asked)
                },
            ) { Text(stringResource(R.string.start)) }
        },
        dismissButton = { TextButton(onClick = onDone) { Text(stringResource(R.string.cancel)) } },
    )
}

/** What a tile of the system asked for, once the driver says yes. */
@Composable
internal fun QuickStarts(
    session: DriveSession,
    phase: Phase,
    asked: QuickStart?,
    record: () -> Unit,
    drive: () -> Unit,
    onDone: () -> Unit,
) {
    QuickStartDialog(asked, phase, onDone) { wanted ->
        // Both start from the first screen.
        if (phase != Phase.Idle) session.closeRoute()
        if (wanted == QuickStart.Record) record() else drive()
    }
}
