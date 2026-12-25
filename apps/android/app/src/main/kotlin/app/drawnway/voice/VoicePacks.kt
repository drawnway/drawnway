package app.drawnway.voice

import android.util.Log
import app.drawnway.PreferenceStore
import app.drawnway.Progress
import app.drawnway.ProviderInput
import app.drawnway.ProviderOutput
import app.drawnway.core.CoreException
import app.drawnway.core.Units
import app.drawnway.core.voiceClips
import app.drawnway.core.voiceSampleClips
import app.drawnway.coreLanguage
import app.drawnway.fromProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

private const val TAG = "VoicePacks"

/** How many files of other apps are open at once: a stuck one keeps its place. */
private const val PROVIDER_CALLS = 4

/** What the screen shows of the recorded voices. */
data class VoicePacksState(
    val packs: List<VoicePack> = emptyList(),
    /** How many packs are being read or written. */
    val running: Int = 0,
    /** Why the last pack was not taken or written, until it is read. */
    val problem: PackProblem? = null,
    val termsAccepted: Boolean = false,
) {
    val busy get() = running > 0

    internal fun started() = copy(running = running + 1, problem = null)

    /** A task that went well does not hide why another one did not. */
    internal fun ended(
        packs: List<VoicePack>,
        problem: PackProblem?,
    ) = copy(packs = packs, running = running - 1, problem = problem ?: this.problem)
}

/** What the packs need from the trip: to name clips in a language, and to be heard. */
internal class VoiceOut(
    val clipLanguage: (languageTag: String?) -> Unit,
    val play: PlayClips,
    /** A voice was just made or brought in: it is the one the driver wants to hear. */
    val chosen: (id: String) -> Unit = {},
)

internal fun interface PlayClips {
    /** [text] is what the clips say, for the engine to say should they not play. */
    fun play(
        text: String,
        files: List<File>,
    )
}

/** Every clip the core can ask for in a language, whatever the units. */
internal fun knownClipIds(languageTag: String): Set<String> =
    Units.entries.flatMapTo(HashSet()) { units -> voiceClips(coreLanguage(languageTag), units).map { it.id } }

/** The recorded voices of the app and the one in use. */
class VoicePacks internal constructor(
    private val store: VoicePackStore,
    private val preferences: PreferenceStore,
    private val scope: CoroutineScope,
    io: CoroutineDispatcher,
    private val out: VoiceOut,
) {
    /** One lane, so that the list read last is the one that stays. */
    private val files = io.limitedParallelism(1)

    /** Other apps serve the picked files here, so one that never answers does not hold [files]. */
    private val providers = io.limitedParallelism(PROVIDER_CALLS)
    private val _state = MutableStateFlow(VoicePacksState())
    val state: StateFlow<VoicePacksState> = _state.asStateFlow()

    private val lock = Any()
    private var wantedId: String? = null

    @Volatile
    private var current: VoicePack? = null

    /** The language the core was last told to name clips in. Guarded by [lock]. */
    private var toldLanguage: String? = null

    fun load() {
        scope.launch(files) {
            store.cleanUp()
            val packs = store.list()
            val accepted = preferences.voicePackTermsAccepted
            _state.update { it.copy(packs = packs, termsAccepted = accepted) }
            apply()
        }
    }

    /** Takes the pack of this id in use, or the voice of the device for null and for an id not here. */
    fun use(id: String?) {
        synchronized(lock) { wantedId = id }
        apply()
    }

    /** What the voice in use has of [ids]. Null leaves the sentence to the speech engine. */
    internal fun recordedFor(ids: List<String>) = current?.recordedFor(ids)

    fun acceptTerms() {
        preferences.voicePackTermsAccepted = true
        _state.update { it.copy(termsAccepted = true) }
    }

    /** Tries a pack. The sample sentence is asked in both units, as a pack may hold either. */
    fun sample(
        pack: VoicePack,
        text: String,
    ) {
        scope.launch(files) {
            val sentences =
                try {
                    Units.entries.map { voiceSampleClips(coreLanguage(pack.manifest.language), it) }
                } catch (e: CoreException) {
                    Log.w(TAG, "No sample sentence (${e.javaClass.simpleName})")
                    emptyList()
                }
            out.play.play(text, pack.sampleFiles(sentences))
        }
    }

    internal fun play(
        text: String,
        files: List<File>,
    ) = out.play.play(text, files)

    /** [open] gives the archive the driver picked. */
    fun import(open: () -> InputStream?) {
        change {
            val archive = store.scratch()
            try {
                // The other app only fills a file. Installing it starts here, after an answer in time.
                val progress = Progress()
                val fetched =
                    scope.fromProvider(providers, progress = progress) {
                        open()?.use { store.fetch(ProviderInput(it, progress) { isActive }, archive) }
                    }
                if (fetched == null) ImportResult.Refused(PackProblem.Failed) else archive.inputStream().use { store.import(it) }
            } finally {
                archive.delete()
            }
        }
    }

    internal fun create(
        manifest: PackManifest,
        clips: List<File>,
    ) {
        change { store.create(manifest, clips) }
    }

    /** [open] gives where the driver chose to write the archive. */
    fun export(
        pack: VoicePack,
        open: () -> OutputStream?,
    ) {
        work {
            val archive = store.scratch()
            try {
                // Written here first, so that a delete asked later cannot take clips from under it.
                archive.outputStream().use { store.export(pack, it) }
                val progress = Progress()
                val copied =
                    scope.fromProvider(providers, progress = progress) {
                        open()
                            ?.let { ProviderOutput(it, progress) { isActive } }
                            ?.use { target -> archive.inputStream().use { it.copyTo(target) } }
                    }
                if (copied == null) PackProblem.Failed else null
            } finally {
                archive.delete()
            }
        }
    }

    fun delete(pack: VoicePack) {
        work {
            store.delete(pack.id)
            null
        }
    }

    fun problemSeen() {
        _state.update { it.copy(problem = null) }
    }

    private fun change(import: suspend () -> ImportResult) {
        var taken: VoicePack? = null
        work(then = { taken?.let { out.chosen(it.id) } }) {
            when (val result = import()) {
                is ImportResult.Imported -> null.also { taken = result.pack }
                is ImportResult.Refused -> result.problem
            }
        }
    }

    private fun work(
        then: () -> Unit = {},
        task: suspend () -> PackProblem?,
    ) {
        _state.update { it.started() }
        scope.launch(files) {
            val problem =
                try {
                    task()
                } catch (e: IOException) {
                    failed(e)
                } catch (e: SecurityException) {
                    failed(e)
                } catch (e: CoreException) {
                    failed(e)
                }
            val packs = store.list()
            _state.update { it.ended(packs, problem) }
            apply()
            then()
        }
    }

    private fun failed(cause: Exception): PackProblem {
        // Only the class is logged: the message may name a file of the driver.
        Log.w(TAG, "A voice pack could not be read or written (${cause.javaClass.simpleName})")
        return PackProblem.Failed
    }

    private fun apply() {
        synchronized(lock) {
            val pack = _state.value.packs.firstOrNull { it.id == wantedId }
            current = pack
            val language = pack?.manifest?.language
            if (language != toldLanguage) {
                toldLanguage = language
                out.clipLanguage(language)
            }
        }
    }
}
