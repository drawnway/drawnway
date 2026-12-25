package app.drawnway.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.R
import app.drawnway.voice.StudioState
import app.drawnway.voice.VoiceStudio

private val TARGET = 64.dp
private const val FIELD_CHARS = 60

/** The whole screen of a recording session. The microphone is asked for only here. */
@Composable
internal fun VoiceRecorder(
    studio: VoiceStudio,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(context.mayRecord()) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    LaunchedEffect(studio) {
        studio.open()
        if (!allowed) ask.launch(Manifest.permission.RECORD_AUDIO)
    }
    // The driver may come back from the system settings with the answer changed, and a
    // recording does not go on behind another screen.
    LifecycleResumeEffect(studio) {
        allowed = context.mayRecord()
        onPauseOrDispose { studio.stop() }
    }
    val state by studio.state.collectAsStateWithLifecycle()
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        DarkBarIcons(MaterialTheme.colorScheme.surface.luminance() > HALF)
        Surface(Modifier.fillMaxSize()) {
            Column(
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            ) {
                if (allowed) RecordingSteps(studio, state, onClose) else Refused(context)
                TextButton(onClick = onClose, modifier = Modifier.fillMaxWidth().heightIn(min = TARGET)) {
                    Text(stringResource(R.string.close))
                }
            }
        }
    }
}

private fun Context.mayRecord() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

@Composable
private fun Refused(context: Context) {
    Text(stringResource(R.string.voice_record_refused), style = MaterialTheme.typography.titleLarge)
    Wide(stringResource(R.string.voice_record_settings)) {
        val page = Uri.fromParts("package", context.packageName, null)
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, page))
    }
}

@Composable
private fun RecordingSteps(
    studio: VoiceStudio,
    state: StudioState,
    onClose: () -> Unit,
) {
    val clip = state.clip ?: return
    var saving by rememberSaveable { mutableStateOf(false) }
    val done = clip.id in state.recorded
    Text(stringResource(R.string.voice_record_progress, state.index + 1, state.clips.size))
    LinearProgressIndicator(progress = { state.recorded.size.toFloat() / state.clips.size }, modifier = Modifier.fillMaxWidth())
    Text(clip.text, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    // Said before the microphone is used, not after.
    Text(stringResource(R.string.voice_own_notice))
    if (state.failed) Text(stringResource(R.string.voice_record_nothing), color = MaterialTheme.colorScheme.error)
    Button(
        onClick = { if (state.recording) studio.stop() else studio.record() },
        modifier = Modifier.fillMaxWidth().heightIn(min = TARGET),
    ) {
        val label =
            when {
                state.recording -> R.string.voice_record_stop
                done -> R.string.voice_record_again
                else -> R.string.voice_record_start
            }
        Text(stringResource(label))
    }
    if (done && !state.recording) Wide(stringResource(R.string.voice_pack_play), studio::playBack)
    Moves(studio, done)
    if (state.recorded.isNotEmpty() && !state.recording) Wide(stringResource(R.string.voice_record_save)) { saving = true }
    if (saving) {
        SaveVoiceDialog(onDismiss = { saving = false }) { name, author, license ->
            saving = false
            studio.save(name, author, license)
            onClose()
        }
    }
}

@Composable
private fun Moves(
    studio: VoiceStudio,
    done: Boolean,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onClick = { studio.move(-1) }, modifier = Modifier.weight(1f).heightIn(min = TARGET)) {
            Text(stringResource(R.string.voice_record_previous))
        }
        OutlinedButton(onClick = { studio.move(1) }, modifier = Modifier.weight(1f).heightIn(min = TARGET)) {
            Text(stringResource(if (done) R.string.voice_record_next else R.string.voice_record_skip))
        }
    }
}

@Composable
private fun Wide(
    label: String,
    onClick: () -> Unit,
) {
    OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = TARGET)) { Text(label) }
}

@Composable
private fun SaveVoiceDialog(
    onDismiss: () -> Unit,
    onSave: (name: String, author: String, license: String) -> Unit,
) {
    val personal = stringResource(R.string.voice_record_license_default)
    var name by rememberSaveable { mutableStateOf("") }
    var author by rememberSaveable { mutableStateOf("") }
    var license by rememberSaveable { mutableStateOf(personal) }
    val complete = listOf(name, author, license).none { it.isBlank() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.voice_record_save)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                Field(stringResource(R.string.voice_record_name), name) { name = it }
                Field(stringResource(R.string.voice_record_author), author) { author = it }
                Field(stringResource(R.string.voice_record_license), license) { license = it }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(name, author, license) }, enabled = complete) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        // The manifest takes no more, and a longer text would be cut off unsaid.
        onValueChange = { onChange(it.take(FIELD_CHARS)) },
        label = { Text(label) },
        singleLine = true,
    )
}

private const val HALF = 0.5f

/** A window of its own has the bar icons of no theme: over a light screen they are set dark, to be seen. */
@Composable
internal fun DarkBarIcons(dark: Boolean) {
    val view = LocalView.current
    SideEffect {
        val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).run {
            isAppearanceLightStatusBars = dark
            isAppearanceLightNavigationBars = dark
        }
    }
}
