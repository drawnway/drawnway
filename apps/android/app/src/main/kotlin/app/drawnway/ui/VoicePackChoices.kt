package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.drawnway.R
import app.drawnway.coreLanguage
import app.drawnway.voice.PackProblem
import app.drawnway.voice.VoicePack
import app.drawnway.voice.VoicePacksState
import java.util.Locale

private val TARGET = 56.dp

/** One recorded voice: the choice of it, and under it what can be done with it. */
@Composable
internal fun VoicePackRow(
    pack: VoicePack,
    selected: Boolean,
    actions: VoicePackActions,
    onPick: () -> Unit,
    onRemove: () -> Unit,
) {
    var removing by rememberSaveable(pack.id) { mutableStateOf(false) }
    var exporting by rememberSaveable(pack.id) { mutableStateOf(false) }
    val shown = LocalResources.current.configuration.locales[0]
    val language = Locale.forLanguageTag(pack.manifest.language).getDisplayName(shown)
    val another = coreLanguage(pack.manifest.language) != coreLanguage(shown.toLanguageTag())
    val label = if (another) R.string.voice_pack_named_other else R.string.voice_pack_named
    Choice(stringResource(label, pack.manifest.name, language, pack.manifest.author), selected, onClick = onPick)
    val sample = stringResource(R.string.voice_sample)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(start = 48.dp)) {
        PackButton(stringResource(R.string.voice_pack_play)) { actions.packs.sample(pack, sample) }
        PackButton(stringResource(R.string.voice_pack_export)) { exporting = true }
        PackButton(stringResource(R.string.delete)) { removing = true }
    }
    if (exporting) {
        AlertDialog(
            onDismissRequest = { exporting = false },
            title = { Text(stringResource(R.string.voice_export_title)) },
            text = { Text(stringResource(R.string.voice_own_notice)) },
            confirmButton = {
                PackButton(stringResource(R.string.voice_pack_export)) {
                    exporting = false
                    actions.export(pack)
                }
            },
            dismissButton = { PackButton(stringResource(R.string.cancel)) { exporting = false } },
        )
    }
    if (removing) {
        AlertDialog(
            onDismissRequest = { removing = false },
            title = { Text(stringResource(R.string.voice_pack_delete_title, pack.manifest.name)) },
            confirmButton = {
                PackButton(stringResource(R.string.delete)) {
                    removing = false
                    onRemove()
                    actions.packs.delete(pack)
                }
            },
            dismissButton = { PackButton(stringResource(R.string.cancel)) { removing = false } },
        )
    }
}

@Composable
private fun PackButton(
    label: String,
    onClick: () -> Unit,
) {
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = TARGET)) { Text(label) }
}

/** Bringing a voice in and recording one. */
@Composable
internal fun VoicePackTools(
    actions: VoicePackActions,
    state: VoicePacksState,
) {
    var asking by rememberSaveable { mutableStateOf(false) }
    var recording by rememberSaveable { mutableStateOf(false) }
    val busy = if (state.busy) R.string.voice_pack_busy else R.string.voice_pack_import
    MenuRow(stringResource(busy)) {
        if (!state.busy) {
            if (state.termsAccepted) actions.pick() else asking = true
        }
    }
    // The microphone would hear the guidance.
    WholeScreenRow(stringResource(R.string.voice_record)) { recording = true }
    if (asking) {
        TermsDialog(onDismiss = { asking = false }) {
            asking = false
            actions.packs.acceptTerms()
            actions.pick()
        }
    }
    state.problem?.let { ProblemDialog(it, actions.packs::problemSeen) }
    if (recording) VoiceRecorder(actions.studio) { recording = false }
}

@Composable
private fun TermsDialog(
    onDismiss: () -> Unit,
    onAccept: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.voice_terms_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.voice_terms))
                Text(stringResource(R.string.file_virus_notice))
            }
        },
        confirmButton = { PackButton(stringResource(R.string.voice_terms_accept), onAccept) },
        dismissButton = { PackButton(stringResource(R.string.cancel), onDismiss) },
    )
}

@Composable
private fun ProblemDialog(
    problem: PackProblem,
    onDismiss: () -> Unit,
) {
    val message =
        when (problem) {
            PackProblem.TooLarge -> R.string.voice_problem_too_large
            PackProblem.NotAPack -> R.string.voice_problem_not_pack
            PackProblem.BadEntry -> R.string.voice_problem_entry
            PackProblem.NoManifest -> R.string.voice_problem_no_manifest
            PackProblem.BadManifest -> R.string.voice_problem_manifest
            PackProblem.UnsupportedLanguage -> R.string.voice_problem_language
            PackProblem.NoClips -> R.string.voice_problem_no_clips
            PackProblem.Failed -> R.string.voice_problem_failed
        }
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(stringResource(message)) },
        confirmButton = { PackButton(stringResource(R.string.close), onDismiss) },
    )
}
