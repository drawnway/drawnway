package app.drawnway.ui

import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.FolderCopyActions
import app.drawnway.FolderProblem
import app.drawnway.R

private val TARGET = 48.dp

/** The switch of the copy in a folder, the folder picked and what to ask when one is. */
@Composable
internal fun FolderCopyRows(actions: FolderCopyActions) {
    val state by actions.state.collectAsStateWithLifecycle()
    val pick =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
            if (tree != null) actions.picked(tree)
        }
    LaunchedEffect(actions) { actions.refresh() }
    SwitchRow(stringResource(R.string.folder_copy_switch), state.on) { on ->
        if (on && state.folder == null) pick.launch(null) else actions.turn(on)
    }
    state.folder?.let { MenuRow(stringResource(R.string.folder_copy_folder, it), onClick = { pick.launch(null) }) }
    if (state.on) state.lastAtMillis?.let { LastCopy(it, state.partly) }
    if (state.encrypted) SealedCopies(state.on, actions.stopSealing)
    state.problem?.let { Note(stringResource(it.text()), MaterialTheme.colorScheme.error) }
    if (state.asking) EncryptDialog(actions)
    state.code?.let { CodeDialog(it, actions) }
}

@Composable
private fun LastCopy(
    atMillis: Long,
    partly: Boolean,
) {
    val format = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL
    Note(stringResource(R.string.folder_copy_last, DateUtils.formatDateTime(LocalContext.current, atMillis, format)))
    if (partly) Note(stringResource(R.string.backup_saved_partly), MaterialTheme.colorScheme.error)
}

/** Told also with the folder copy off: the copies on the driver's server are encrypted with the same key. */
@Composable
private fun SealedCopies(
    toFolder: Boolean,
    stop: () -> Unit,
) {
    var asking by rememberSaveable { mutableStateOf(false) }
    Note(stringResource(if (toFolder) R.string.folder_copy_encrypted else R.string.folder_copy_server_encrypted))
    MenuRow(stringResource(R.string.folder_copy_open), onClick = { asking = true })
    if (!asking) return
    AlertDialog(
        onDismissRequest = { asking = false },
        text = { Text(stringResource(R.string.folder_copy_open_ask)) },
        confirmButton = {
            TextButton(
                onClick = {
                    asking = false
                    stop()
                },
                modifier = Modifier.heightIn(min = TARGET),
            ) { Text(stringResource(R.string.folder_copy_open)) }
        },
        dismissButton = {
            TextButton(onClick = { asking = false }, modifier = Modifier.heightIn(min = TARGET)) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun EncryptDialog(actions: FolderCopyActions) {
    var encrypt by rememberSaveable { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = actions.cancel,
        title = { Text(stringResource(R.string.folder_copy_switch)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.folder_copy_encrypt_help))
                SwitchRow(stringResource(R.string.folder_copy_encrypt), encrypt) { encrypt = it }
            }
        },
        confirmButton = {
            TextButton(onClick = { actions.encrypt(encrypt) }, modifier = Modifier.heightIn(min = TARGET)) {
                Text(stringResource(R.string.folder_copy_continue))
            }
        },
        dismissButton = {
            TextButton(onClick = actions.cancel, modifier = Modifier.heightIn(min = TARGET)) { Text(stringResource(R.string.close)) }
        },
    )
}

/** Shown once. A touch outside or back does not put it away, so it is not lost by accident. */
@Composable
private fun CodeDialog(
    code: String,
    actions: FolderCopyActions,
) {
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.recovery_code_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.recovery_code_warning), color = MaterialTheme.colorScheme.error)
                SelectionContainer { Text(code, style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace) }
            }
        },
        confirmButton = {
            TextButton(onClick = actions.written, modifier = Modifier.heightIn(min = TARGET)) {
                Text(stringResource(R.string.recovery_code_written))
            }
        },
        dismissButton = {
            TextButton(onClick = actions.cancel, modifier = Modifier.heightIn(min = TARGET)) { Text(stringResource(R.string.close)) }
        },
    )
}

@StringRes
private fun FolderProblem.text(): Int =
    when (this) {
        FolderProblem.Folder -> R.string.folder_copy_refused
        FolderProblem.Copy -> R.string.folder_copy_failed
        FolderProblem.Key -> R.string.folder_copy_no_key
    }
