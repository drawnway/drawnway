package app.drawnway.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.LineActions
import app.drawnway.R
import app.drawnway.core.Point
import app.drawnway.core.routeNoteMaxChars
import app.drawnway.voice.NoteTake
import app.drawnway.voice.NoteVoices

/** Leaves a note at a place of the route, written or said. It is heard when the vehicle gets near. */
@Composable
internal fun NoteDialog(
    at: Point,
    line: LineActions,
    onDone: () -> Unit,
    /** After the note is kept, and not when it is given up. */
    onSaved: () -> Unit = {},
    /** How far along the route [at] is, when it was chosen by that. */
    alongM: Double? = null,
) {
    var text by rememberSaveable { mutableStateOf("") }
    val most = remember { routeNoteMaxChars().toInt() }
    val voices = line.noteVoices
    val take = voices?.take?.collectAsStateWithLifecycle()?.value ?: NoteTake.Nothing
    val untitled = stringResource(R.string.note_voice_text)
    val dismiss = {
        voices?.forget()
        onDone()
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.note_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { typed -> if (typed.length <= most) text = typed },
                    supportingText = { Text(stringResource(R.string.note_help)) },
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                voices?.let { NoteRecorder(it, take, text.ifBlank { untitled }) }
            }
        },
        confirmButton = {
            val said = take == NoteTake.Taken
            TextButton(
                onClick = {
                    onDone()
                    // The recording is let go of once it is in the file.
                    if (said) line.addVoiceNote(at, text.ifBlank { untitled }, alongM) else line.addNote(at, text, alongM)
                    onSaved()
                },
                enabled = take != NoteTake.Recording && (said || text.isNotBlank()),
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = dismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun NoteRecorder(
    voices: NoteVoices,
    take: NoteTake,
    text: String,
) {
    val context = LocalContext.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { voices.record() }
    // The microphone never stays open behind another screen.
    DisposableEffect(voices) { onDispose(voices::stop) }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { voices.stop() }
    // A dialog that went away with its route may have left a recording for another place.
    LaunchedEffect(voices) { voices.forget() }
    val recording = take == NoteTake.Recording
    FilledTonalButton(
        onClick = {
            when {
                recording -> voices.stop()
                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> voices.record()
                else -> ask.launch(Manifest.permission.RECORD_AUDIO)
            }
        },
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) {
        Icon(painterResource(if (recording) R.drawable.ic_stop else R.drawable.ic_mic), contentDescription = null)
        Text(stringResource(recordLabel(take)), Modifier.padding(start = 8.dp))
    }
    if (take == NoteTake.Taken) {
        FilledTonalButton(onClick = { voices.hearDraft(text) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Icon(painterResource(R.drawable.ic_play), contentDescription = null)
            Text(stringResource(R.string.note_hear), Modifier.padding(start = 8.dp))
        }
    }
    Text(
        stringResource(if (take == NoteTake.Failed) R.string.note_not_recorded else R.string.note_voice_goes),
        style = MaterialTheme.typography.bodySmall,
        color = if (take == NoteTake.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

private fun recordLabel(take: NoteTake): Int =
    when (take) {
        NoteTake.Recording -> R.string.note_stop
        NoteTake.Taken -> R.string.note_again
        NoteTake.Nothing, NoteTake.Failed -> R.string.note_record
    }
