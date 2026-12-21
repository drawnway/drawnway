package app.drawnway.nav

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

private const val TAG = "Speaker"

/** How long a dead engine is left alone before it is started again. */
private const val RECONNECT_AFTER_MS = 15_000L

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
 *
 * The engine is a service of another app and can die or be updated in the middle of a trip. A
 * prompt that finds it dead starts it again, so the voice comes back by itself.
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

    private val appContext = context.applicationContext
    private val lock = Any()
    private var ready = false
    private var failed = false
    private var waiting: Pending? = null
    private var connectedAtMs = 0L

    /**
     * Plays on the phone's own speaker even when the car is connected. Sound goes where the
     * system sends it otherwise, which is the car over Bluetooth.
     */
    @Volatile
    var onPhoneSpeaker = false

    /** The utterance being written to [clip], to be played from there once it is whole. */
    @Volatile
    private var rendering: String? = null
    private val clip = File(appContext.cacheDir, "prompt.wav")
    private val player = AtomicReference<MediaPlayer?>(null)

    /** The utterance that holds audio focus now. Set and cleared from several threads. */
    private val playing = AtomicReference<String?>(null)

    /** The language the engine speaks now, so the binder call to change it is made only when it changes. */
    @Volatile
    private var engineTag: String? = null

    @Volatile
    private var engine: TextToSpeech = connect()

    private fun connect(): TextToSpeech {
        connectedAtMs = SystemClock.elapsedRealtime()
        // A new engine starts on its own default language.
        engineTag = null
        return TextToSpeech(appContext) { status ->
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
    }

    /** Starts a new engine in place of a dead one. Called with [lock] held. */
    private fun reconnect() {
        Log.i(TAG, "Starting the speech engine again")
        failed = false
        ready = false
        engine.shutdown()
        engine = connect()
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

                    // A prompt written to a file is only half done: it still has to be played.
                    override fun onDone(utteranceId: String) =
                        if (utteranceId == rendering) playClip(utteranceId) else finish(utteranceId, true)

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
                    failed && SystemClock.elapsedRealtime() - connectedAtMs >= RECONNECT_AFTER_MS -> {
                        reconnect()
                        waiting = Pending(id, text, languageTag)
                        Decision.Wait
                    }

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
        val speaker = if (onPhoneSpeaker) phoneSpeaker() else null
        val asked =
            if (speaker == null) {
                rendering = null
                engine.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), utterance)
            } else {
                // The engine plays in its own process, where no output can be chosen. So it
                // writes the prompt to a file and this app plays it on the speaker.
                engine.stop()
                rendering = utterance
                engine.synthesizeToFile(text, Bundle(), clip, utterance)
            }
        if (asked != TextToSpeech.SUCCESS) {
            // The engine is gone. The next prompt starts a new one.
            synchronized(lock) { failed = true }
            release(utterance)
            onFinished(id, false)
        }
    }

    /** The speaker of the phone, where this Android version lets a player be sent to it. */
    private fun phoneSpeaker(): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        return audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
    }

    /** Plays the prompt the engine wrote to [clip], on the phone's speaker. */
    private fun playClip(utterance: String) {
        rendering = null
        val speaker = phoneSpeaker()
        // A stop or a newer prompt may have come while the engine was writing.
        if (playing.get() != utterance || speaker == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            finish(utterance, false)
            return
        }
        val clipPlayer = MediaPlayer()
        player.getAndSet(clipPlayer)?.release()
        val end = { succeeded: Boolean ->
            if (player.compareAndSet(clipPlayer, null)) {
                clipPlayer.release()
                finish(utterance, succeeded)
            }
        }
        try {
            clipPlayer.setAudioAttributes(attributes)
            clipPlayer.setDataSource(clip.path)
            clipPlayer.setPreferredDevice(speaker)
            clipPlayer.setOnCompletionListener { end(true) }
            clipPlayer.setOnErrorListener { _, _, _ ->
                end(false)
                true
            }
            clipPlayer.prepare()
            clipPlayer.start()
        } catch (e: IOException) {
            Log.w(TAG, "The prompt could not be played on the phone speaker (${e.javaClass.simpleName})")
            end(false)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "The prompt could not be played on the phone speaker (${e.javaClass.simpleName})")
            end(false)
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
        rendering = null
        player.getAndSet(null)?.release()
        playing.get()?.let(::release)
    }

    fun close() {
        stop()
        engine.shutdown()
        audio.abandonAudioFocusRequest(focus)
        clip.delete()
    }
}
