package app.drawnway.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.drawnway.R

/** Before the first link: it carries the whole line, the place it starts from included. */
@Composable
internal fun LinkNoteDialog(
    onDismiss: () -> Unit,
    onShare: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.share_link)) },
        text = { Text(stringResource(R.string.link_note)) },
        confirmButton = { TextButton(onClick = onShare) { Text(stringResource(R.string.share)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Shown while [route] holds one whose line does not fit a link: its file is offered instead. */
@Composable
internal fun LinkTooLongDialog(
    route: String?,
    onDismiss: () -> Unit,
    onShareFile: (String) -> Unit,
) {
    if (route == null) return
    val shareFile = {
        onDismiss()
        onShareFile(route)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.share_link)) },
        text = { Text(stringResource(R.string.link_too_long)) },
        confirmButton = { TextButton(onClick = shareFile) { Text(stringResource(R.string.share_file)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
