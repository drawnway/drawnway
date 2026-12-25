package app.drawnway.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import app.drawnway.core.NoteSound
import app.drawnway.core.routeNoteMaxSoundBytes
import app.drawnway.core.routeNoteSounds
import app.drawnway.direct
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException

private const val TAG = "NoteVoices"

/** Heard at the wheel, in one breath. */
private const val LONGEST_MS = 10_000L

/** Enough for speech, and small inside a route file. */
private const val RATE = 16_000
private const val BITS_PER_SECOND = 32_000

/** A note being said into the phone. */
enum class NoteTake {
    Nothing,
    Recording,

    /** There is a recording to hear, to keep or to make again. */
    Taken,

    /** The microphone gave nothing that can be kept. */
    Failed,
}

/** The sounds of the notes of the open route, kept as files while it is open for the player to read. */
internal class NoteSounds(
    private val folder: File,
    private val read: (ByteArray) -> List<NoteSound> = { routeNoteSounds(it.direct()) },
) {
    private fun file(clip: String) = File(folder, "$clip.m4a")

    /** Takes the sounds of a route file. Those of the route before go, unless it is [driven] still. */
    fun take(
        route: ByteArray,
        driven: Boolean,
    ) {
        val sounds = read(route)
        try {
            if (!driven) {
                val wanted = sounds.map { file(it.clip) }.toSet()
                folder
                    .listFiles()
                    .orEmpty()
                    .filterNot(wanted::contains)
                    .forEach(File::delete)
            }
            if (sounds.isEmpty()) return
            folder.mkdirs()
            for (sound in sounds) {
                file(sound.clip).takeIf { it.length() != sound.audio.size.toLong() }?.writeBytes(sound.audio)
            }
        } catch (e: IOException) {
            // The note is then read out by the voice in use.
            Log.w(TAG, "The sound of a note was not kept (${e.javaClass.simpleName})")
        }
    }

    /** The file that says a sentence made of [clips], when it is a note left with a voice. */
    fun recordedFor(clips: List<String>): Recorded? =
        clips
            .singleOrNull()
            ?.let(::file)
            ?.takeIf(File::isFile)
            ?.let { Recorded(listOf(it)) }
}

/** Records a note in the voice of the driver, and plays it. */
class NoteVoices internal constructor(
    private val context: Context,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    /** Plays a file, or says the text should it not play. */
    private val play: (String, File) -> Unit,
) {
    private val draft = File(context.cacheDir, "note-draft.m4a")
    internal val sounds = NoteSounds(File(context.noBackupFilesDir, "note-sounds"))
    private val _take = MutableStateFlow(NoteTake.Nothing)
    val take: StateFlow<NoteTake> = _take.asStateFlow()
    private var stopped = CompletableDeferred<Unit>()
    private var unwanted = false
    private var cleaning: Job? = null

    /** Records until [stop], or for as long as a note may be. Used from the main thread, as [stop] is. */
    fun record() {
        if (_take.value == NoteTake.Recording) return
        val end = CompletableDeferred<Unit>()
        stopped = end
        unwanted = false
        _take.value = NoteTake.Recording
        scope.launch {
            cleaning?.join()
            val heard = withContext(io) { recorded(end) }
            if (unwanted) withContext(io) { draft.delete() }
            _take.value =
                when {
                    unwanted -> NoteTake.Nothing
                    heard -> NoteTake.Taken
                    else -> NoteTake.Failed
                }
        }
    }

    fun stop() {
        stopped.complete(Unit)
    }

    /** Lets go of what was recorded. What is still being recorded goes once the recorder has let go of it. */
    fun forget() {
        stop()
        if (_take.value == NoteTake.Recording) {
            unwanted = true
        } else {
            _take.value = NoteTake.Nothing
            cleaning = scope.launch(io) { draft.delete() }
        }
    }

    fun hearDraft(text: String) = play(text, draft)

    fun hear(
        text: String,
        clip: String,
    ) {
        sounds.recordedFor(listOf(clip))?.let { play(text, it.files.first()) }
    }

    /** What was recorded, to be put in the route file. Null when it cannot be read. */
    internal suspend fun recording(): ByteArray? =
        withContext(io) {
            try {
                draft.readBytes()
            } catch (e: IOException) {
                Log.w(TAG, "A recorded note could not be read (${e.javaClass.simpleName})")
                null
            }
        }

    private suspend fun recorded(end: CompletableDeferred<Unit>): Boolean {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
        val recorder = newRecorder()
        return try {
            recorder.begin()
            withTimeoutOrNull(LONGEST_MS) { end.await() }
            recorder.stop()
            draft.length() in 1L..routeNoteMaxSoundBytes().toLong()
        } catch (e: IOException) {
            failed(e)
        } catch (e: IllegalStateException) {
            failed(e)
        } catch (
            // MediaRecorder throws a bare RuntimeException when it was stopped before it heard anything.
            @Suppress("TooGenericExceptionCaught") e: RuntimeException,
        ) {
            failed(e)
        } finally {
            recorder.release()
        }
    }

    private fun newRecorder(): MediaRecorder =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }

    // recorded() checks the permission, and a refusal that comes after is caught there.
    @SuppressLint("MissingPermission")
    private fun MediaRecorder.begin() {
        setAudioSource(MediaRecorder.AudioSource.MIC)
        setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        setAudioChannels(1)
        setAudioSamplingRate(RATE)
        setAudioEncodingBitRate(BITS_PER_SECOND)
        setOutputFile(draft.path)
        prepare()
        start()
    }

    private fun failed(cause: Exception): Boolean {
        Log.w(TAG, "A note was not recorded (${cause.javaClass.simpleName})")
        return false
    }
}
