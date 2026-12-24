package app.drawnway.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.nav.VoiceOption
import app.drawnway.nav.VoiceTone
import app.drawnway.nav.accentName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val ENGINE_TRIES = 10
private const val ENGINE_WAIT_MS = 1_500L

/**
 * Which voice of the speech engine reads the prompts, among those it has for the language
 * spoken, and the recorded voices. The engine names its voices with codes, so they are
 * numbered here, and picking one says a line in it.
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
    val recorded by actions.voicePacks.packs.state
        .collectAsStateWithLifecycle()
    val sample = stringResource(R.string.voice_sample)
    val pick = { name: String? ->
        actions.change { it.copy(voiceName = name, voicePackId = null) }
        actions.sampleVoice(sample)
    }
    // With a single voice there is nothing to choose between, until a recorded one is there.
    if (voices.size > 1 || recorded.packs.isNotEmpty()) {
        val engine = if (voices.size > 1) voices else emptyList()
        val active = recorded.packs.firstOrNull { it.id == preferences.voicePackId }
        val chosen = preferences.voiceName?.takeIf { name -> engine.any { it.name == name } }
        GroupTitle(stringResource(R.string.voice_choice))
        Column(Modifier.selectableGroup()) {
            Choice(stringResource(R.string.language_system), active == null && chosen == null) { pick(null) }
            val names = voiceNames(engine, stringArrayResource(R.array.voice_names_low), stringArrayResource(R.array.voice_names_high))
            engine.forEachIndexed { index, voice ->
                val label = if (voice.installed) R.string.voice_named else R.string.voice_named_download
                Choice(stringResource(label, names[index]), active == null && chosen == voice.name) { pick(voice.name) }
            }
            recorded.packs.forEach { pack ->
                VoicePackRow(
                    pack = pack,
                    selected = pack === active,
                    actions = actions.voicePacks,
                    onPick = { actions.change { it.copy(voicePackId = pack.id) } },
                    onRemove = { if (pack === active) actions.change { it.copy(voicePackId = null) } },
                )
            }
        }
    }
    VoicePackTools(actions.voicePacks, recorded)
}

/**
 * A name of a person for each voice, by how it sounds: the engine has only codes for them. A
 * voice that could not be heard, or one past the names there are, keeps its number. The country
 * is added when the voices are of more than one.
 */
@Composable
private fun voiceNames(
    voices: List<VoiceOption>,
    low: Array<String>,
    high: Array<String>,
): List<String> {
    val numbered = voices.indices.map { stringResource(R.string.voice_numbered, it + 1) }
    val shown = LocalResources.current.configuration.locales[0]
    val manyAccents = voices.distinctBy { it.country }.size > 1
    val accents = voices.map { voice -> if (manyAccents) accentName(voice.country, shown) else null }
    var lows = 0
    var highs = 0
    return voices.mapIndexed { index, voice ->
        val name =
            when (voice.tone) {
                VoiceTone.Low -> low.getOrNull(lows++)?.let { stringResource(R.string.voice_low, it) }
                VoiceTone.High -> high.getOrNull(highs++)?.let { stringResource(R.string.voice_high, it) }
                null -> null
            }
        val called = name ?: numbered[index]
        accents[index]?.let { stringResource(R.string.voice_accent, called, it) } ?: called
    }
}
