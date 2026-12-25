package app.drawnway.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.LineActions
import app.drawnway.MOST_FILES
import app.drawnway.R
import app.drawnway.Rehearsal
import app.drawnway.RoutesBrought
import app.drawnway.TrackQuestion
import app.drawnway.core.RouteNote
import app.drawnway.core.routeNoteMaxChars
import app.drawnway.signDrawable

private val TARGET = 56.dp

/** Which line of a file to follow. None is lost: all of them can be joined too. */
@Composable
internal fun TrackDialog(
    question: TrackQuestion,
    actions: LineActions,
) {
    val names = question.tracks.mapIndexed { index, track -> track.name ?: stringResource(R.string.tracks_unnamed, index + 1) }
    AlertDialog(
        onDismissRequest = actions.dropTracks,
        title = { Text(stringResource(R.string.tracks_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                question.tracks.forEachIndexed { index, track ->
                    MenuRow("${names[index]} · ${rememberDistanceText(track.lengthM)}") { actions.openTrack(index) }
                }
                MenuRow(stringResource(R.string.tracks_each)) { actions.openEachTrack(names) }
                MenuRow(stringResource(R.string.tracks_join)) { actions.openTrack(null) }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = actions.dropTracks, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/** How many routes came in, and whether any file was left out. */
@Composable
internal fun BroughtDialog(
    brought: RoutesBrought,
    onSeen: () -> Unit,
) {
    val lines =
        listOfNotNull(
            if (brought.added > 0) pluralStringResource(R.plurals.brought_added, brought.added, brought.added) else null,
            if (brought.known > 0) pluralStringResource(R.plurals.brought_known, brought.known, brought.known) else null,
            if (brought.refused > 0) pluralStringResource(R.plurals.brought_refused, brought.refused, brought.refused) else null,
            brought.failed.takeIf { it.isNotEmpty() }?.joinToString("\n"),
            if (brought.left > 0) pluralStringResource(R.plurals.brought_left, brought.left, brought.left, MOST_FILES) else null,
        )
    AlertDialog(
        onDismissRequest = onSeen,
        text = {
            Text(
                lines.joinToString("\n"),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            TextButton(onClick = onSeen, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.close)) }
        },
    )
}

/** Writes a note at a place of the route. The voice reads it when the vehicle gets near. */
@Composable
internal fun NoteDialog(
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by rememberSaveable { mutableStateOf("") }
    val most = remember { routeNoteMaxChars().toInt() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.note_title)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { typed -> if (typed.length <= most) text = typed },
                supportingText = { Text(stringResource(R.string.note_help)) },
                maxLines = 4,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { onSave(text) }, enabled = text.isNotBlank(), modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/** The notes of the open route in the order they are driven past, and the look at its junctions. */
@Composable
internal fun LineRows(
    notes: List<RouteNote>,
    turns: Int,
    actions: LineActions,
) {
    if (turns > 0) {
        OutlinedButton(onClick = actions.rehearse, modifier = Modifier.fillMaxWidth().heightIn(min = TARGET)) {
            Text(stringResource(R.string.rehearse))
        }
    }
    if (notes.isEmpty()) return
    Text(
        stringResource(R.string.notes_on_route),
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.semantics { heading() },
    )
    for (note in notes) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(note.text, style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(R.string.along_route, rememberDistanceText(note.atM)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(onClick = { actions.removeNote(note) }, modifier = Modifier.size(TARGET)) {
                Icon(painterResource(R.drawable.ic_remove), contentDescription = stringResource(R.string.note_remove, note.text))
            }
        }
    }
}

/** One hard junction at a time: the map looks at it the way the vehicle comes in. */
@Composable
internal fun RehearsalPanel(
    rehearsal: Rehearsal,
    actions: LineActions,
) {
    BackHandler(onBack = actions.endRehearsal)
    val stop = rehearsal.current
    if (stop == null) {
        Text(stringResource(R.string.rehearse_none), style = MaterialTheme.typography.titleMedium)
        PrimaryButton(stringResource(R.string.close), actions.endRehearsal)
        return
    }
    Text(
        stringResource(R.string.rehearse_step, rehearsal.index + 1, rehearsal.stops.size),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        Icon(painterResource(signDrawable(stop.sign)), contentDescription = null, tint = routeColor(), modifier = Modifier.size(TARGET))
        Column(Modifier.padding(start = 16.dp)) {
            Text(stringResource(signLabel(stop.sign)), style = MaterialTheme.typography.headlineSmall)
            val where = listOfNotNull(stop.street, stringResource(R.string.along_route, rememberDistanceText(stop.atM)))
            Text(where.joinToString(" · "), style = MaterialTheme.typography.bodyLarge)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
        val back = rehearsal.index > 0
        OutlinedButton(
            onClick = { if (back) actions.rehearseNext(-1) else actions.endRehearsal() },
            modifier = Modifier.weight(1f).heightIn(min = TARGET),
        ) { Text(stringResource(if (back) R.string.back else R.string.close)) }
        val last = rehearsal.index == rehearsal.stops.lastIndex
        FilledTonalButton(onClick = { actions.rehearseNext(1) }, modifier = Modifier.weight(1f).heightIn(min = TARGET)) {
            Text(stringResource(if (last) R.string.tour_done else R.string.tour_next))
        }
    }
}
