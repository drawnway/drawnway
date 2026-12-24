package app.drawnway.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.drawnway.R

/** What the app does that is worth being shown how, with the labels of the buttons each text names. */
internal enum class HowTo(
    @param:StringRes val title: Int,
    @param:StringRes val text: Int,
    @param:StringRes vararg val controls: Int,
) {
    Own(R.string.howto_own, R.string.howto_own_text, R.string.open_route, R.string.draw_route, R.string.join_route),
    Avoid(
        R.string.howto_avoid,
        R.string.howto_avoid_text,
        R.string.menu,
        R.string.refused_list_title,
        R.string.avoided_lift,
        R.string.refused_hours_always,
    ),
    Electric(
        R.string.howto_electric,
        R.string.howto_electric_text,
        R.string.menu,
        R.string.settings_vehicle,
        R.string.electric_on,
        R.string.electric_find,
        R.string.route_details,
    ),
    Tolls(R.string.howto_tolls, R.string.howto_tolls_text, R.string.route_details, R.string.toll_correct),
    Record(R.string.howto_record, R.string.howto_record_text, R.string.record_route),
    Stages(R.string.howto_stages, R.string.howto_stages_text, R.string.folder_put, R.string.stages_on),
    Voice(R.string.howto_voice, R.string.howto_voice_text, R.string.command_say, R.string.command_examples),
    Offline(R.string.howto_offline, R.string.howto_offline_text, R.string.menu, R.string.offline_maps),
}

/** The guide: one subject open at a time, and the way back to the opening. */
@Composable
internal fun HowToDialog(
    onTour: () -> Unit,
    onDismiss: () -> Unit,
) {
    var open by rememberSaveable { mutableStateOf<HowTo?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.learn, stringResource(R.string.app_name))) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (subject in HowTo.entries) {
                    Subject(subject, open == subject) { open = subject.takeIf { it != open } }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
        dismissButton = { TextButton(onClick = onTour) { Text(stringResource(R.string.howto_tour)) } },
    )
}

@Composable
private fun Subject(
    subject: HowTo,
    open: Boolean,
    onTap: () -> Unit,
) {
    val state = stringResource(if (open) R.string.folder_open else R.string.folder_closed)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClick = onTap)
                .semantics { stateDescription = state }
                .heightIn(min = 56.dp),
    ) {
        Text(stringResource(subject.title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(24.dp).rotate(if (open) OPEN_CHEVRON else 0f))
    }
    if (!open) return
    val labels = subject.controls.map { stringResource(it) }.toTypedArray()
    Text(stringResource(subject.text, *labels), modifier = Modifier.padding(bottom = 16.dp))
}
