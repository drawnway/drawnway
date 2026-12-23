package app.drawnway.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.BuildConfig
import app.drawnway.R
import app.drawnway.core.MapNoteKind
import app.drawnway.core.MapNoteOutcome
import app.drawnway.core.Point
import app.drawnway.core.mapNoteMaxChars
import app.drawnway.core.mapNoteRequest
import app.drawnway.nav.NoteSending
import app.drawnway.nav.NoteService
import app.drawnway.placeText
import app.drawnway.wholeText
import kotlinx.coroutines.launch

@get:StringRes
private val MapNoteKind.label: Int
    get() =
        when (this) {
            MapNoteKind.ROAD_MISSING -> R.string.report_kind_road_missing
            MapNoteKind.WRONG_DIRECTION -> R.string.report_kind_direction
            MapNoteKind.WRONG_LIMIT -> R.string.report_kind_limit
            MapNoteKind.CLOSED -> R.string.report_kind_closed
            MapNoteKind.OTHER -> R.string.report_kind_other
        }

@get:StringRes
internal val NoteSending.message: Int
    get() =
        when (this) {
            NoteSending.NoConnection -> {
                R.string.report_no_connection
            }

            is NoteSending.Answered -> {
                when (outcome) {
                    MapNoteOutcome.SENT -> R.string.report_sent
                    MapNoteOutcome.TOO_MANY -> R.string.report_too_many
                    MapNoteOutcome.REFUSED -> R.string.report_refused
                    MapNoteOutcome.UNREADABLE -> R.string.report_unsure
                }
            }
        }

/** Whether the driver may tap Send again: never when the note is, or may be, already there. */
internal val NoteSending?.maySend: Boolean
    get() =
        this !is NoteSending.Answered || outcome == MapNoteOutcome.TOO_MANY || outcome == MapNoteOutcome.REFUSED

/** What a dialog made again knows of its note: one still [underWay] then was not heard of since. */
internal fun sendingBefore(
    underWay: Boolean,
    answered: MapNoteOutcome?,
): NoteSending? = (if (underWay) MapNoteOutcome.UNREADABLE else answered)?.let(NoteSending::Answered)

/** Reports a problem of the map at [spot], the place the driver pressed. */
@Composable
internal fun ReportProblemButton(spot: Point) {
    val names = LocalAlwaysAvoided.current.names
    var asking by rememberSaveable(spot.lat, spot.lng) { mutableStateOf(false) }
    TextButton(
        onClick = {
            // The spot is on screen now, so its street can be read from the map.
            names.note(spot)
            asking = true
        },
        modifier = Modifier.heightIn(min = 48.dp),
    ) { Text(stringResource(R.string.report_problem)) }
    if (asking) ReportDialog(spot, names.of(spot), onDone = { asking = false })
}

/** From the menu there is no pressed place yet: says how to point at one. */
@Composable
internal fun ReportHowDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.report_problem)) },
        text = { Text(stringResource(R.string.report_how)) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
private fun ReportDialog(
    spot: Point,
    street: String?,
    onDone: () -> Unit,
) {
    var kind by rememberSaveable { mutableStateOf(MapNoteKind.ROAD_MISSING) }
    var text by rememberSaveable { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    // Kept past a dialog made again while a note was on its way: nobody heard what became of it.
    var underWay by rememberSaveable { mutableStateOf(false) }
    // Kept too, or a dialog made again would offer to send a note that is already there.
    var answered by rememberSaveable { mutableStateOf<MapNoteOutcome?>(null) }
    var result by remember { mutableStateOf(sendingBefore(underWay, answered)) }
    val scope = rememberCoroutineScope()
    val service = remember { NoteService("Drawnway/${BuildConfig.VERSION_NAME} (${BuildConfig.APPLICATION_ID})") }
    val sent = result == NoteSending.Answered(MapNoteOutcome.SENT)
    AlertDialog(
        // A note on its way cannot be called back, so the dialog waits for the answer.
        onDismissRequest = { if (!sending) onDone() },
        title = { Text(stringResource(R.string.report_problem)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!sent) {
                    ReportForm(kind, text, editable = !sending, onKind = { kind = it }, onText = { text = it })
                    ReportWhere(spot, street)
                }
                result?.let { Text(stringResource(it.message), Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
            }
        },
        confirmButton = {
            if (!sent) {
                TextButton(
                    enabled = !sending && result.maySend && text.isNotBlank(),
                    onClick = {
                        val note = mapNoteRequest(kind, text, spot)
                        if (note != null) {
                            sending = true
                            underWay = true
                            result = null
                            answered = null
                            scope.launch {
                                val sent = service.send(note)
                                result = sent
                                answered = (sent as? NoteSending.Answered)?.outcome
                                sending = false
                                underWay = false
                            }
                        }
                    },
                ) { Text(stringResource(if (sending) R.string.report_sending else R.string.report_send)) }
            }
        },
        dismissButton = {
            TextButton(onClick = onDone, enabled = !sending) { Text(stringResource(if (sent) R.string.close else R.string.cancel)) }
        },
    )
}

/** Where the note goes, and what it means to send it, read before Send. */
@Composable
private fun ReportWhere(
    spot: Point,
    street: String?,
) {
    Text(stringResource(R.string.report_place), style = MaterialTheme.typography.titleSmall)
    Text(listOfNotNull(street, placeText(spot)).joinToString("\n"))
    Text(stringResource(R.string.report_public), style = MaterialTheme.typography.titleMedium)
}

@Composable
private fun ReportForm(
    kind: MapNoteKind,
    text: String,
    editable: Boolean,
    onKind: (MapNoteKind) -> Unit,
    onText: (String) -> Unit,
) {
    val max = remember { mapNoteMaxChars().toInt() }
    Column {
        for (choice in MapNoteKind.entries) {
            Choice(stringResource(choice.label), choice == kind) { if (editable) onKind(choice) }
        }
    }
    OutlinedTextField(
        value = text,
        onValueChange = { onText(wholeText(it, max)) },
        enabled = editable,
        label = { Text(stringResource(R.string.report_text)) },
        minLines = 2,
        modifier = Modifier.fillMaxWidth(),
    )
}
