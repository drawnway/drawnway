package app.drawnway.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.CloudActions
import app.drawnway.CloudProblem
import app.drawnway.CloudState
import app.drawnway.R
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val TARGET = 48.dp

/** Opens the backup on a server of the driver. */
@Composable
internal fun CloudBackupRow(actions: CloudActions) {
    var open by rememberSaveable { mutableStateOf(false) }
    MenuRow(stringResource(R.string.cloud_title), onClick = { open = true })
    if (open) CloudBackupDialog(actions, onDismiss = { open = false })
}

@Composable
private fun CloudBackupDialog(
    actions: CloudActions,
    onDismiss: () -> Unit,
) {
    val state by actions.state.collectAsStateWithLifecycle()
    LaunchedEffect(actions) { actions.refresh() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.cloud_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                val server = state.server
                if (server == null) CloudForm(state.busy, actions) else CloudFolder(server, state, actions)
                CloudNews(state)
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = TARGET)) { Text(stringResource(R.string.close)) }
        },
    )
}

@Composable
private fun CloudForm(
    busy: Boolean,
    actions: CloudActions,
) {
    var address by rememberSaveable { mutableStateOf("") }
    var user by rememberSaveable { mutableStateOf("") }
    // Not saveable: saved state is written out by the system, and the password stays out of it.
    val password = remember { TextFieldState() }
    Text(stringResource(R.string.cloud_help))
    OutlinedTextField(
        value = address,
        onValueChange = { address = it },
        label = { Text(stringResource(R.string.cloud_address)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = user,
        onValueChange = { user = it },
        label = { Text(stringResource(R.string.cloud_user)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedSecureTextField(password, label = { Text(stringResource(R.string.cloud_password)) }, modifier = Modifier.fillMaxWidth())
    Button(
        onClick = { actions.connect(address, user, password.text.toString()) },
        enabled = !busy && address.isNotBlank(),
        modifier = Modifier.fillMaxWidth().heightIn(min = TARGET),
    ) { Text(stringResource(R.string.cloud_connect)) }
}

@Composable
private fun CloudFolder(
    server: String,
    state: CloudState,
    actions: CloudActions,
) {
    val busy = state.busy
    Text(server)
    state.sentAt?.let { Text(stringResource(R.string.cloud_sent_at, rememberDayAndTime(it))) }
    Button(onClick = actions.save, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = TARGET)) {
        Text(stringResource(R.string.cloud_save))
    }
    SwitchRow(stringResource(R.string.cloud_auto), state.auto, actions.turnAuto)
    var asking by rememberSaveable { mutableStateOf(false) }
    if (asking) CloudQuestion(R.string.cloud_restore, R.string.cloud_restore_ask, onDismiss = { asking = false }, actions.restore)
    OutlinedButton(onClick = { asking = true }, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = TARGET)) {
        Text(stringResource(R.string.cloud_restore))
    }
    var deleting by rememberSaveable { mutableStateOf(false) }
    if (deleting) CloudQuestion(R.string.cloud_delete, R.string.cloud_delete_ask, onDismiss = { deleting = false }, actions.delete)
    TextButton(onClick = { deleting = true }, enabled = !busy, modifier = Modifier.heightIn(min = TARGET)) {
        Text(stringResource(R.string.cloud_delete))
    }
    TextButton(onClick = actions.forget, enabled = !busy, modifier = Modifier.heightIn(min = TARGET)) {
        Text(stringResource(R.string.cloud_forget))
    }
}

@Composable
private fun CloudQuestion(
    @StringRes title: Int,
    @StringRes text: Int,
    onDismiss: () -> Unit,
    onYes: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = { Text(stringResource(text)) },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    onYes()
                },
                modifier = Modifier.heightIn(min = TARGET),
            ) { Text(stringResource(title)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = TARGET)) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun CloudNews(state: CloudState) {
    val problem = state.problem ?: state.autoProblem
    val news =
        when {
            state.busy -> R.string.cloud_busy
            problem != null -> problem.text()
            else -> state.note?.let(::noteText)
        } ?: return
    Text(
        stringResource(news),
        color = if (problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

@StringRes
private fun CloudProblem.text(): Int =
    when (this) {
        CloudProblem.BadAddress -> R.string.cloud_bad_address
        CloudProblem.Unreachable -> R.string.cloud_unreachable
        CloudProblem.Busy -> R.string.cloud_server_busy
        CloudProblem.Refused -> R.string.cloud_refused
        CloudProblem.NoFolder -> R.string.cloud_no_folder
        CloudProblem.NoBackup -> R.string.cloud_no_backup
        CloudProblem.BadAnswer -> R.string.cloud_bad_answer
        CloudProblem.Storage -> R.string.cloud_storage
        CloudProblem.Backup -> R.string.error_backup
        CloudProblem.Changed -> R.string.cloud_changed
    }

/** A moment as the device writes a date and a time. */
@Composable
private fun rememberDayAndTime(atMs: Long): String {
    val locale = LocalResources.current.configuration.locales[0]
    return remember(atMs, locale) {
        DateTimeFormatter
            .ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .withLocale(locale)
            .format(Instant.ofEpochMilli(atMs).atZone(ZoneId.systemDefault()))
    }
}
