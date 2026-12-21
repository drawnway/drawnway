package app.drawnway.nav

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

private const val TAG = "Speaker"

/** A request that arrived before the speech engine was ready. */
private data class Pending(
    val id: ULong,
    val text: String,
    val languageTag: String,
)

/** What [Speaker.speak] does with a request, decided under the lock and carried out after it. */
private enum class Decision { Reject, Wait, Play }

/**
 * Plays one utterance at a time with the system speech engine and reports when each one ends.
 * It knows nothing about priorities or queues: the core decides what is said and when.
 */
class Speaker(
    context: Context,
    private val onFinished: (id: ULong, succeeded: Boolean) -> Unit,
    private val onVoiceMissing: () -> Unit,
) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes =
        AudioAttributes
            .Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    private val focus =
        AudioFocusRequest
            .Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes)
            .build()

    private val lock = Any()
    private var ready = false
    private var failed = false
    private var waiting: Pending? = null

    /** The utterance that holds audio focus now. Set and cleared from several threads. */
    private val playing = AtomicReference<String?>(null)

    /** The language the engine speaks now, so the binder call to change it is made only when it changes. */
    @Volatile
    private var engineTag: String? = null

    private val engine: TextToSpeech =
        TextToSpeech(context.applicationContext) { status ->
            // The listener goes in before anyone can speak, or the first utterance ends unheard.
            val started = status == TextToSpeech.SUCCESS && configure()
            synchronized(lock) {
                ready = started
                failed = !started
                val next = waiting
                waiting = null
                if (next != null) {
                    // Keep this handoff ordered with stop(): it may already have removed the request.
                    if (started) play(next.id, next.text, next.languageTag) else onFinished(next.id, false)
                }
            }
        }

    private fun configure(): Boolean {
        if (engine.setAudioAttributes(attributes) != TextToSpeech.SUCCESS) {
            // Speech still plays, on the default stream, so this is not fatal.
            Log.w(TAG, "The engine refused the navigation audio attributes")
        }
        val listening =
            engine.setOnUtteranceProgressListener(
                object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String) = Unit

                    override fun onDone(utteranceId: String) = finish(utteranceId, true)

                    @Deprecated("Replaced by the overload with an error code, which calls this one.")
                    override fun onError(utteranceId: String) = finish(utteranceId, false)

                    // The core asked for the stop, so it is not waiting for an answer.
                    override fun onStop(
                        utteranceId: String,
                        interrupted: Boolean,
                    ) = release(utteranceId)
                },
            )
        // Without the listener no utterance would ever be reported as finished.
        if (listening != TextToSpeech.SUCCESS) Log.w(TAG, "The engine refused the progress listener")
        return listening == TextToSpeech.SUCCESS
    }

    /**
     * Gives audio focus back, unless a newer utterance took it: the end of an interrupted
     * prompt arrives after the next one started.
     */
    private fun release(utteranceId: String) {
        // The engine hands back an equal string, not the same object, and the swap compares
        // objects: so the stored one is compared by value and then swapped out itself.
        val current = playing.get()
        if (current == utteranceId && playing.compareAndSet(current, null)) {
            audio.abandonAudioFocusRequest(focus)
        }
    }

    private fun finish(
        utteranceId: String,
        succeeded: Boolean,
    ) {
        release(utteranceId)
        utteranceId.toULongOrNull()?.let { onFinished(it, succeeded) }
    }

    fun speak(
        id: ULong,
        text: String,
        languageTag: String,
    ) {
        var superseded: ULong? = null
        val decision =
            synchronized(lock) {
                when {
                    failed -> {
                        Decision.Reject
                    }

                    !ready -> {
                        // The engine is still starting. Keep only the newest request.
                        superseded = waiting?.id
                        waiting = Pending(id, text, languageTag)
                        Decision.Wait
                    }

                    else -> {
                        Decision.Play
                    }
                }
            }
        // The callbacks run outside the lock: they reach into the core and may come back here.
        superseded?.let { onFinished(it, false) }
        when (decision) {
            Decision.Reject -> onFinished(id, false)
            Decision.Wait -> Unit
            Decision.Play -> play(id, text, languageTag)
        }
    }

    private fun play(
        id: ULong,
        text: String,
        languageTag: String,
    ) {
        if (!useLanguage(languageTag)) {
            // A voice of another language would read this text as nonsense. Stay silent.
            onVoiceMissing()
            onFinished(id, false)
            return
        }
        val utterance = id.toString()
        playing.set(utterance)
        // Focus asks other apps to lower their sound. It is not a condition to speak: Android
        // refuses it to an app in the background, and a trip goes on with the screen off.
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            Log.i(TAG, "Audio focus was not granted, speaking without it")
        }
        if (engine.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), utterance) != TextToSpeech.SUCCESS) {
            release(utterance)
            onFinished(id, false)
        }
    }

    /** Switches the engine to [languageTag] when it is not on it. False when no voice exists. */
    private fun useLanguage(languageTag: String): Boolean {
        if (languageTag == engineTag) return true
        val result = engine.setLanguage(Locale.forLanguageTag(languageTag))
        val usable = result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED
        if (usable) engineTag = languageTag
        return usable
    }

    /** Stops the current utterance, if any. Only one utterance plays at a time, so it takes no id. */
    fun stop() {
        val started =
            synchronized(lock) {
                waiting = null
                ready
            }
        if (started) engine.stop()
        playing.get()?.let(::release)
    }

    fun close() {
        stop()
        engine.shutdown()
        audio.abandonAudioFocusRequest(focus)
    }
}
