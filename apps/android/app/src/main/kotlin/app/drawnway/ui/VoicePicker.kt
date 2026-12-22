package app.drawnway.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.nav.VoiceOption
import app.drawnway.nav.VoiceTone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val ENGINE_TRIES = 10
private const val ENGINE_WAIT_MS = 1_500L

/**
 * Which voice of the speech engine reads the prompts, among those it has for the language
 * spoken. The engine names its voices with codes, so they are numbered here, and picking one
 * says a line in it. Nothing is shown when the engine has a single voice.
 */
@Composable
internal fun VoicePicker(
    preferences: Preferences,
    actions: MenuActions,
) {
    // The list is asked again when the language changes: each language has its own voices.
    val voices by produceState(emptyList<VoiceOption>(), preferences.language) {
        // The menu is built with the screen, often before the speech engine has started.
        var tries = 0
        while (value.isEmpty() && tries < ENGINE_TRIES) {
            value = withContext(Dispatchers.Default) { actions.voices() }
            if (value.isEmpty()) delay(ENGINE_WAIT_MS)
            tries++
        }
    }
    if (voices.size < 2) return
    val sample = stringResource(R.string.voice_sample)
    val pick = { name: String? ->
        actions.change { it.copy(voiceName = name) }
        actions.sampleVoice(sample)
    }
    val chosen = preferences.voiceName?.takeIf { name -> voices.any { it.name == name } }
    GroupTitle(stringResource(R.string.voice_choice))
    Column(Modifier.selectableGroup()) {
        Choice(stringResource(R.string.language_system), chosen == null) { pick(null) }
        val names = voiceNames(voices, stringArrayResource(R.array.voice_names_low), stringArrayResource(R.array.voice_names_high))
        voices.forEachIndexed { index, voice ->
            val label = if (voice.installed) R.string.voice_named else R.string.voice_named_download
            Choice(stringResource(label, names[index]), chosen == voice.name) { pick(voice.name) }
        }
    }
}

/**
 * A name of a person for each voice, by how it sounds: the engine has only codes for them. A
 * voice that could not be heard, or one past the names there are, keeps its number.
 */
@Composable
private fun voiceNames(
    voices: List<VoiceOption>,
    low: Array<String>,
    high: Array<String>,
): List<String> {
    val numbered = voices.indices.map { stringResource(R.string.voice_numbered, it + 1) }
    var lows = 0
    var highs = 0
    return voices.mapIndexed { index, voice ->
        val name =
            when (voice.tone) {
                VoiceTone.Low -> low.getOrNull(lows++)?.let { stringResource(R.string.voice_low, it) }
                VoiceTone.High -> high.getOrNull(highs++)?.let { stringResource(R.string.voice_high, it) }
                null -> null
            }
        name ?: numbered[index]
    }
}
