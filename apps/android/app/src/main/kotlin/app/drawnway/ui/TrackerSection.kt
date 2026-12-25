package app.drawnway.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.drawnway.R
import app.drawnway.TrackerActions
import app.drawnway.TrackerProblem
import app.drawnway.TrackerState

@StringRes
internal fun TrackerProblem.text(): Int =
    when (this) {
        TrackerProblem.BadAddress -> R.string.tracker_bad_address
        TrackerProblem.BadToken -> R.string.tracker_bad_token
        TrackerProblem.Unreachable -> R.string.tracker_unreachable
        TrackerProblem.TokenRefused -> R.string.tracker_refused
        TrackerProblem.BadAnswer -> R.string.tracker_bad_answer
        TrackerProblem.NoDevices -> R.string.tracker_no_devices
        TrackerProblem.NoPosition -> R.string.tracker_no_position
        TrackerProblem.Storage -> R.string.tracker_storage
    }

/** Why the tracker gave nothing, said aloud as well as shown. */
@Composable
internal fun TrackerProblemText(
    problem: TrackerProblem,
    modifier: Modifier = Modifier,
) {
    Text(
        stringResource(problem.text()),
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodyLarge,
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** The setup of the driver's own Traccar server: address and token, then which device is the vehicle. */
@Composable
internal fun TrackerSection(
    tracker: TrackerState,
    actions: TrackerActions,
) {
    GroupTitleWithHelp(stringResource(R.string.tracker_title), HowTo.Tracker)
    val server = tracker.server
    if (server == null) {
        Note(stringResource(R.string.tracker_what))
        TrackerForm(tracker.busy, actions)
    } else {
        TrackerDevices(server, tracker, actions)
    }
    // Once it is ready the row of the vehicle says it.
    tracker.problem?.takeUnless { tracker.ready }?.let { TrackerProblemText(it, Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) }
}

@Composable
private fun TrackerForm(
    busy: Boolean,
    actions: TrackerActions,
) {
    var address by rememberSaveable { mutableStateOf("") }
    // Not saveable: saved state is written out by the system, and the token stays out of it.
    val token = remember { TextFieldState() }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(horizontal = 24.dp)) {
        OutlinedTextField(
            value = address,
            onValueChange = { address = it },
            label = { Text(stringResource(R.string.tracker_address)) },
            placeholder = { Text(stringResource(R.string.tracker_address_hint)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedSecureTextField(
            state = token,
            label = { Text(stringResource(R.string.tracker_token)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Button(
            onClick = { actions.check(address, token.text.toString()) },
            enabled = !busy && address.isNotBlank() && token.text.isNotBlank(),
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        ) {
            Text(stringResource(if (busy) R.string.tracker_checking else R.string.tracker_check))
        }
    }
}

@Composable
private fun TrackerDevices(
    server: String,
    tracker: TrackerState,
    actions: TrackerActions,
) {
    Text(server, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = 24.dp))
    if (tracker.device == null && tracker.devices.isNotEmpty()) Note(stringResource(R.string.tracker_which))
    Column(Modifier.selectableGroup()) {
        // After a restart only the device picked is known.
        for (device in tracker.devices.ifEmpty { listOfNotNull(tracker.device) }) {
            Choice(device.name, tracker.device?.id == device.id) { actions.pick(device) }
        }
    }
    // The place takes the map, so on a trip it asks to end that first.
    val wholeScreen = LocalWholeScreen.current
    val showPlace = LocalShowPlace.current
    if (tracker.ready) {
        Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
            TrackedCarRow(tracker, actions) { place -> wholeScreen { showPlace(place) } }
        }
        Note(stringResource(R.string.tracker_where))
    } else if (tracker.devices.isEmpty()) {
        Button(
            onClick = actions.list,
            enabled = !tracker.busy,
            modifier = Modifier.padding(horizontal = 24.dp).fillMaxWidth().heightIn(min = 56.dp),
        ) {
            Text(stringResource(if (tracker.busy) R.string.tracker_checking else R.string.tracker_list))
        }
    }
    TextButton(onClick = actions.forget, modifier = Modifier.padding(horizontal = 12.dp).heightIn(min = 56.dp)) {
        Text(stringResource(R.string.tracker_forget))
    }
}
