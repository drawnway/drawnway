package app.drawnway.voice

import android.content.Context
import android.util.Log
import app.drawnway.core.CoreException
import app.drawnway.core.Language
import app.drawnway.core.Units
import app.drawnway.core.VoiceClip
import app.drawnway.core.voiceClips
import app.drawnway.spokenTag
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "VoiceStudio"

/** What a recording session walks through: the clips of one language. */
internal class StudioPlan(
    val languageTag: String,
    val clips: List<VoiceClip>,
)

/** A recording session as the screen shows it. */
data class StudioState(
    val clips: List<VoiceClip> = emptyList(),
    val index: Int = 0,
    val recorded: Set<String> = emptySet(),
    val recording: Boolean = false,
    /** The last recording gave nothing that could be kept. */
    val failed: Boolean = false,
) {
    val clip: VoiceClip? get() = clips.getOrNull(index)
}

/**
 * Records the driver's own voice, clip by clip. The recordings stay on the device in [drafts],
 * one folder per language, so a session can be left and taken up again.
 */
class VoiceStudio internal constructor(
    private val recorder: Recorder,
    private val drafts: File,
    private val packs: VoicePacks,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val plan: () -> StudioPlan,
) {
    private val _state = MutableStateFlow(StudioState())
    val state: StateFlow<StudioState> = _state.asStateFlow()

    private val stopAsked = AtomicBoolean(false)

    @Volatile
    private var languageTag = ""

    private val folder: File get() = File(drafts, languageTag)

    private fun draft(id: String) = File(folder, "$id.wav")

    /** Reads the clip list and starts at the first clip not yet recorded. */
    fun open() {
        _state.value = StudioState()
        scope.launch(io) {
            val next =
                try {
                    plan()
                } catch (e: CoreException) {
                    Log.w(TAG, "The clip list could not be read (${e.javaClass.simpleName})")
                    return@launch
                }
            languageTag = next.languageTag
            val recorded = next.clips.map { it.id }.filterTo(HashSet()) { draft(it).isFile }
            val start = next.clips.indexOfFirst { it.id !in recorded }.coerceAtLeast(0)
            _state.value = StudioState(next.clips, start, recorded)
        }
    }

    fun move(by: Int) {
        stop()
        _state.update { it.copy(index = (it.index + by).coerceIn(0, (it.clips.size - 1).coerceAtLeast(0)), failed = false) }
    }

    /** Records the clip shown, in place of what was recorded of it before. */
    fun record() {
        val before = _state.value
        val clip = before.clip
        if (clip == null || before.recording) return
        stopAsked.set(false)
        _state.value = before.copy(recording = true, failed = false)
        scope.launch(io) {
            val kept = keep(clip.id)
            _state.update {
                it.copy(recording = false, failed = !kept, recorded = if (kept) it.recorded + clip.id else it.recorded)
            }
        }
    }

    fun stop() {
        stopAsked.set(true)
    }

    fun playBack() {
        val clip = _state.value.clip ?: return
        val file = draft(clip.id)
        if (file.isFile && !_state.value.recording) packs.play(clip.text, listOf(file))
    }

    /** Makes a pack of what is recorded. It appears among the voices to choose. */
    fun save(
        name: String,
        author: String,
        license: String,
    ) {
        val named = packText(name, PACK_TEXT_CHARS)
        val by = packText(author, PACK_TEXT_CHARS)
        val terms = packText(license, PACK_TEXT_CHARS)
        if (named != null && by != null && terms != null) {
            packs.create(PackManifest(named, languageTag, by, terms), _state.value.recorded.map(::draft))
        }
    }

    /** Records and writes one clip. False when nothing was heard or it could not be written. */
    private suspend fun keep(id: String): Boolean {
        val samples = recorder.record(stopAsked::get)?.let { trimSilence(it, RECORD_RATE) }
        return samples != null && samples.isNotEmpty() && write(draft(id), waveBytes(samples, RECORD_RATE))
    }

    private fun write(
        file: File,
        bytes: ByteArray,
    ): Boolean =
        try {
            folder.mkdirs()
            file.writeBytes(bytes)
            true
        } catch (_: IOException) {
            false
        }
}

/** The studio of the app, for the clips of the [spoken] language in its units. */
internal fun voiceStudioOf(
    context: Context,
    packs: VoicePacks,
    scope: CoroutineScope,
    io: CoroutineDispatcher,
    spoken: () -> Pair<Language, Units>,
) = VoiceStudio(Recorder(context), File(context.filesDir, "voice-drafts"), packs, scope, io) {
    val (language, units) = spoken()
    StudioPlan(language.spokenTag(), voiceClips(language, units))
}
