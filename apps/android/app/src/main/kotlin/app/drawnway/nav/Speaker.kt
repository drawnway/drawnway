package app.drawnway.nav

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import app.drawnway.Preferences
import app.drawnway.VoiceOutput
import app.drawnway.voice.Recorded
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

private const val TAG = "Speaker"

/** How long a dead engine is left alone before it is started again. */
private const val RECONNECT_AFTER_MS = 15_000L

/** How long a prompt may take before the engine is taken for dead: a base, plus time per character. */
private const val PROMPT_LIMIT_BASE_MS = 10_000L
private const val PROMPT_LIMIT_PER_CHAR_MS = 250L

/** Not a number, so the end of a sample is never reported to the core as the end of a prompt. */
private const val SAMPLE_ID = "sample"

/** How long an engine that is starting is waited for by a prompt that has clips to say instead. */
private const val START_LIMIT_MS = 2_500L

/** A request that arrived before the speech engine was ready. */
internal class Pending(
    val id: ULong,
    val text: String,
    val languageTag: String,
    val recorded: Recorded?,
) {
    /** How long it waits for the engine. Null when nothing but the engine can say it. */
    val startLimitMs: Long? get() = START_LIMIT_MS.takeIf { recorded != null }
}

/** The clips of a part of a sentence the engine was asked for, in case it fails after taking it. */
internal data class Spare(
    val utterance: String,
    val text: String,
    val files: List<File>,
)

/** The clips to play in place of the prompt that [failed], unless it was stopped or another one plays now. */
internal fun Spare?.insteadOf(
    failed: String,
    playing: String?,
): Spare? = takeIf { it != null && it.utterance == failed && playing == failed }

/**
 * One try at saying an utterance. The clips said in place of the engine carry the same utterance,
 * so a try is told from the next one by the object, never by its text.
 */
internal class Attempt(
    val utterance: String,
    val byEngine: Boolean,
)

/**
 * The try the engine reports on, or null when it reports late: what took the place of its try,
 * clips or another prompt, has an end of its own.
 */
internal fun Attempt?.askedOfEngine(utterance: String): Attempt? = this?.takeIf { it.byEngine && it.utterance == utterance }

/** What [Speaker.speak] does with a request, decided under the lock and carried out after it. */
internal enum class Decision { Reject, Wait, Play }

/** The speech engine, as a request finds it. */
internal enum class EngineState { Ready, Starting, Failed }

/** Clips of a whole sentence need no engine. Those of a part of it are for when there is none. */
internal fun decide(
    recorded: Recorded?,
    engine: EngineState,
): Decision =
    when {
        recorded?.whole == true || engine == EngineState.Ready -> Decision.Play
        engine == EngineState.Starting -> Decision.Wait
        else -> if (recorded != null) Decision.Play else Decision.Reject
    }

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
    /** No voice reads this language. */
    private val onVoiceMissing: (languageTag: String) -> Unit,
    /** The phone speaker was chosen and the prompt could not be sent to it. */
    private val onSpeakerRefused: () -> Unit,
    /** A prompt was heard in this language, which proves the language has a voice. */
    private val onVoiceHeard: (languageTag: String) -> Unit,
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
    private var spare: Spare? = null

    /**
     * Plays on the phone's own speaker even when the car is connected. Sound goes where the
     * system sends it otherwise, which is the car over Bluetooth.
     */
    @Volatile
    var onPhoneSpeaker = false

    /**
     * The voice the driver picked among those the engine has for a language, by the engine's
     * name for it. Null, or a name of another language, leaves the engine's own choice.
     */
    @Volatile
    var voiceName: String? = null
        set(value) {
            field = value
            // The next prompt sets the language again, and the voice with it.
            engineTag = null
        }

    /** How loud prompts are, from 0 to 1 of the volume the phone is set to. */
    @Volatile
    var volume = 1f

    /**
     * Guards [rendering] and the handoff of [player]: the engine reports on its own thread
     * while the core stops and starts prompts on another.
     */
    private val clipLock = Any()

    /** The utterance being written to [clip], to be played from there once it is whole. */
    private var rendering: String? = null

    /** The utterance [player] plays. Guarded by [clipLock]. */
    private var clipOwner: String? = null
    private val clip = File(appContext.cacheDir, "prompt.wav")
    private val player = AtomicReference<MediaPlayer?>(null)

    /** The sentences of a recorded voice. They share the focus and the timeout of the engine's. */
    private val sequence = ClipSequence(attributes)

    /** Ends a prompt whose end the engine never reports, which is how a dead engine looks. */
    private val watchdog = Handler(Looper.getMainLooper())

    /** What holds audio focus now. Set and cleared from several threads. */
    private val playing = AtomicReference<Attempt?>(null)

    /** The utterance last started and the language it is in. */
    @Volatile
    private var spoken: Pair<String, String>? = null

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
                    if (started || next.recorded != null) {
                        play(next.id.toString(), next.text, next.languageTag, next.recorded)
                    } else {
                        onFinished(next.id, false)
                    }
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
                    override fun onDone(utteranceId: String) {
                        val attempt = playing.get().askedOfEngine(utteranceId) ?: return
                        if (!playClip(attempt)) finish(attempt, true)
                    }

                    @Deprecated("Replaced by the overload with an error code, which calls this one.")
                    override fun onError(utteranceId: String) {
                        playing.get().askedOfEngine(utteranceId)?.let(::fail)
                    }

                    // The core asked for the stop, so it is not waiting for an answer.
                    override fun onStop(
                        utteranceId: String,
                        interrupted: Boolean,
                    ) {
                        playing.get().askedOfEngine(utteranceId)?.let(::release)
                    }
                },
            )
        // Without the listener no utterance would ever be reported as finished.
        if (listening != TextToSpeech.SUCCESS) Log.w(TAG, "The engine refused the progress listener")
        return listening == TextToSpeech.SUCCESS
    }

    /**
     * Ends [attempt] and gives audio focus back. False when it is not the one playing any more:
     * whatever took its place, or stopped it, answers for the prompt.
     */
    private fun release(attempt: Attempt): Boolean {
        if (!playing.compareAndSet(attempt, null)) return false
        // The attempt is the token its own timeout was posted with.
        watchdog.removeCallbacksAndMessages(attempt)
        audio.abandonAudioFocusRequest(focus)
        return true
    }

    private fun finish(
        attempt: Attempt,
        succeeded: Boolean,
    ) {
        if (!release(attempt)) return
        if (succeeded) spoken?.takeIf { it.first == attempt.utterance }?.let { onVoiceHeard(it.second) }
        onFinished.report(attempt.utterance, succeeded)
    }

    /** The engine could not say a prompt it had taken: what there is of it in clips is said instead. */
    private fun fail(attempt: Attempt) {
        val said =
            synchronized(lock) {
                // The clips may have been begun already, when its time ran out.
                if (playing.get() !== attempt) return
                val instead = spare.insteadOf(attempt.utterance, attempt.utterance)
                if (instead != null) spare = null
                instead != null && beginClips(attempt.utterance, instead.text, instead.files)
            }
        if (!said) finish(attempt, false)
    }

    /** The engine is taking too long to start: [pending] is said with the clips there are of it. */
    private fun stopWaiting(pending: Pending) {
        val id = pending.id.toString()
        val said =
            synchronized(lock) {
                if (waiting !== pending) return
                waiting = null
                begin(id, pending.text, pending.languageTag, pending.recorded)
            }
        if (!said) onFinished.report(id, false)
    }

    /** [recorded] is what a recorded voice has of [text]. */
    fun speak(
        id: ULong,
        text: String,
        languageTag: String,
        recorded: Recorded? = null,
    ) {
        val pending = Pending(id, text, languageTag, recorded)
        var superseded: ULong? = null
        val decision =
            synchronized(lock) {
                val whole = recorded?.whole == true
                val due = failed && SystemClock.elapsedRealtime() - connectedAtMs >= RECONNECT_AFTER_MS
                if (due && !whole) {
                    // Before the new engine: it can report a failed start from its constructor.
                    waiting = pending
                    reconnect()
                    Decision.Wait
                } else {
                    decide(recorded, engineState).also {
                        // A request still waiting for the engine is older than this one.
                        if (it != Decision.Reject) {
                            superseded = waiting?.id
                            waiting = pending.takeIf { _ -> it == Decision.Wait }
                        }
                    }
                }
            }
        // The callbacks run outside the lock: they reach into the core and may come back here.
        superseded?.let { onFinished(it, false) }
        when (decision) {
            Decision.Reject -> onFinished(id, false)
            Decision.Wait -> pending.startLimitMs?.let { watchdog.postDelayed({ stopWaiting(pending) }, it) }
            Decision.Play -> play(id.toString(), text, languageTag, recorded)
        }
    }

    private fun play(
        utterance: String,
        text: String,
        languageTag: String,
        recorded: Recorded?,
    ) {
        // Under the lock a sample is let in under, so none slips in between its check and here.
        if (!synchronized(lock) { begin(utterance, text, languageTag, recorded) }) onFinished.report(utterance, false)
    }

    /** Starts [utterance]. False when it could not be, with nothing left to end. Called with [lock] held. */
    private fun begin(
        utterance: String,
        text: String,
        languageTag: String,
        recorded: Recorded?,
    ): Boolean {
        sequence.stop()
        spare = null
        return when {
            recorded == null -> {
                beginEngine(utterance, text, languageTag)
            }

            // Clips that cannot be played leave the whole sentence to the engine, when there is one.
            recorded.whole -> {
                beginClips(utterance, text, recorded.files) || (ready && beginEngine(utterance, text, languageTag))
            }

            // The first instruction alone is better than silence, and worse than both.
            else -> {
                val asked = engineState == EngineState.Ready && beginEngine(utterance, text, languageTag)
                // The engine reports from its own thread, and waits for the lock held here.
                if (asked) spare = Spare(utterance, text, recorded.files)
                asked || beginClips(utterance, text, recorded.files)
            }
        }
    }

    /** Called with [lock] held. */
    private val engineState
        get() =
            when {
                failed -> EngineState.Failed
                ready -> EngineState.Ready
                else -> EngineState.Starting
            }

    /** Called with [lock] held. */
    private fun beginClips(
        utterance: String,
        text: String,
        files: List<File>,
    ): Boolean {
        // What the engine is saying or writing makes way, as it does for a prompt of its own.
        if (ready) engine.stop()
        synchronized(clipLock) {
            rendering = null
            clipOwner = null
            player.getAndSet(null)?.release()
        }
        spoken = null
        val attempt = Attempt(utterance, byEngine = false)
        claim(attempt, text)
        val output = ClipOutput(volume.coerceIn(0f, 1f), chosenSpeaker(), onSpeakerRefused)
        val started = sequence.start(utterance, files, output) { finish(attempt, it) }
        if (!started) release(attempt)
        return started
    }

    /** Takes the timeout and the audio focus for [attempt]. */
    private fun claim(
        attempt: Attempt,
        text: String,
    ) {
        // Each timeout carries its attempt as the token, so the end of one prompt never
        // takes away the timeout of the next.
        playing.getAndSet(attempt)?.let(watchdog::removeCallbacksAndMessages)
        val timeout = Message.obtain(watchdog) { expire(attempt) }.apply { obj = attempt }
        watchdog.sendMessageDelayed(timeout, PROMPT_LIMIT_BASE_MS + PROMPT_LIMIT_PER_CHAR_MS * text.length)
        // Focus asks other apps to lower their sound. It is not a condition to speak: Android
        // refuses it to an app in the background, and a trip goes on with the screen off.
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            Log.i(TAG, "Audio focus was not granted, speaking without it")
        }
    }

    /** The speaker of the phone when the driver chose it, and null to leave the choice to the system. */
    private fun chosenSpeaker(): AudioDeviceInfo? {
        val speaker = if (onPhoneSpeaker) phoneSpeaker(audio) else null
        // The prompt is still spoken, where the system sends it: silence would be worse. The driver is told.
        if (onPhoneSpeaker && speaker == null) onSpeakerRefused()
        return speaker
    }

    /** Called with [lock] held. */
    private fun beginEngine(
        utterance: String,
        text: String,
        languageTag: String,
    ): Boolean {
        if (!useLanguage(languageTag)) {
            // A dead engine refuses every language too, and has no list of voices to give.
            if (engine.voices == null) {
                failed = true
            } else {
                // A voice of another language would read this text as nonsense. Stay silent.
                onVoiceMissing(languageTag)
            }
            return false
        }
        spoken = utterance to languageTag
        val attempt = Attempt(utterance, byEngine = true)
        claim(attempt, text)
        val speaker = chosenSpeaker()
        val asked =
            if (speaker == null) {
                synchronized(clipLock) { rendering = null }
                engine.speak(text, TextToSpeech.QUEUE_FLUSH, spoken(volume), utterance)
            } else {
                // The engine plays in its own process, where no output can be chosen. So it
                // writes the prompt to a file and this app plays it on the speaker.
                engine.stop()
                synchronized(clipLock) { rendering = utterance }
                engine.synthesizeToFile(text, Bundle(), clip, utterance)
            }
        if (asked != TextToSpeech.SUCCESS) {
            // The engine is gone. The next prompt starts a new one.
            failed = true
            release(attempt)
        }
        return asked == TextToSpeech.SUCCESS
    }

    /**
     * Nothing was reported for too long. What there is of the prompt in clips is said instead of
     * the engine. Without them the prompt fails, and the next one starts a new engine.
     */
    private fun expire(attempt: Attempt) {
        val utterance = attempt.utterance
        val said =
            synchronized(lock) {
                // Taken in one step: a prompt that started meanwhile keeps its focus and its player.
                if (!playing.compareAndSet(attempt, null)) return
                Log.w(TAG, "The end of a prompt was not reported")
                // Clips that run too long say nothing about the engine.
                if (!sequence.stop(utterance)) failed = true
                synchronized(clipLock) {
                    if (rendering == utterance) rendering = null
                    if (clipOwner == utterance) {
                        clipOwner = null
                        player.getAndSet(null)?.release()
                    }
                }
                val instead = spare.insteadOf(utterance, utterance)
                spare = null
                val begun = instead != null && beginClips(utterance, instead.text, instead.files)
                if (!begun) audio.abandonAudioFocusRequest(focus)
                begun
            }
        // Outside the lock: it reaches into the core and may come back here.
        if (!said) onFinished.report(utterance, false)
    }

    /**
     * Plays the prompt the engine wrote to [clip], on the phone's speaker. False when
     * [attempt] was not written to the file, so there is nothing to play.
     */
    private fun playClip(attempt: Attempt): Boolean {
        val utterance = attempt.utterance
        val speaker = phoneSpeaker(audio)
        val clipPlayer =
            synchronized(clipLock) {
                // A newer prompt may be the one being written now: its mark stays.
                if (rendering != utterance) return false
                rendering = null
                // A stop may have come while the engine was writing. Checked and published in
                // one step, so a stop either prevents this player or finds it.
                if (playing.get() !== attempt || speaker == null) {
                    null
                } else {
                    clipOwner = utterance
                    MediaPlayer().also { player.getAndSet(it)?.release() }
                }
            }
        if (clipPlayer == null || speaker == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            fail(attempt)
            return true
        }
        val end = { succeeded: Boolean ->
            if (player.compareAndSet(clipPlayer, null)) {
                clipPlayer.release()
                if (succeeded) finish(attempt, true) else fail(attempt)
            }
        }
        try {
            clipPlayer.setAudioAttributes(attributes)
            volume.let { clipPlayer.setVolume(it, it) }
            clipPlayer.setDataSource(clip.path)
            if (!clipPlayer.setPreferredDevice(speaker)) {
                Log.w(TAG, "The phone speaker was refused, the prompt plays where the system sends it")
                onSpeakerRefused()
            }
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
        return true
    }

    /** Switches the engine to [languageTag] when it is not on it. False when no voice exists. */
    private fun useLanguage(languageTag: String): Boolean {
        if (languageTag == engineTag) return true
        val result = engine.setLanguage(Locale.forLanguageTag(languageTag))
        val usable = result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED
        if (usable) {
            engineTag = languageTag
            val wanted = voiceName
            val voice = wanted?.let { name -> engine.offlineVoices(languageTag).firstOrNull { it.name == name } }
            // A voice the engine refuses leaves the one of the language, which still guides.
            if (voice != null && engine.setVoice(voice) != TextToSpeech.SUCCESS) {
                Log.w(TAG, "The engine refused the voice picked and speaks in its own")
            }
            // Another voice was picked while this one was being set, and this call may have
            // set its own after that one: the next prompt sets the voice again.
            if (voiceName != wanted) engineTag = null
        }
        return usable
    }

    /**
     * Says [text] in the voice chosen, so the driver hears what was picked. It goes where the
     * prompts of a trip go, and never over one: a prompt being said is not interrupted, and
     * one that comes takes the place of the sample.
     */
    fun sample(
        text: String,
        languageTag: String,
        recorded: Recorded? = null,
    ) {
        // Checked and started in one step: a prompt that starts meanwhile waits for the lock
        // and then takes the place of the sample, never the other way around.
        synchronized(lock) {
            if ((ready || recorded != null) && playing.get() == null) begin(SAMPLE_ID, text, languageTag, recorded)
        }
    }

    /** Stops the current utterance, if any. Only one utterance plays at a time, so it takes no id. */
    fun stop() {
        val started =
            synchronized(lock) {
                waiting = null
                spare = null
                ready
            }
        if (started) engine.stop()
        sequence.stop()
        synchronized(clipLock) {
            rendering = null
            clipOwner = null
            player.getAndSet(null)?.release()
        }
        playing.get()?.let(::release)
    }

    fun close() {
        stop()
        watchdog.removeCallbacksAndMessages(null)
        engine.shutdown()
        audio.abandonAudioFocusRequest(focus)
        clip.delete()
    }
}

/** Tells the core how a prompt of its own ended. The sample of a voice is not one. */
private fun ((ULong, Boolean) -> Unit).report(
    utterance: String,
    succeeded: Boolean,
) {
    utterance.toULongOrNull()?.let { this(it, succeeded) }
}

/** The speaker of the phone, where this Android version lets a player be sent to it. */
private fun phoneSpeaker(audio: AudioManager): AudioDeviceInfo? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
    return audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
}

/** The engine's parameters for a prompt played by the engine itself. */
private fun spoken(volume: Float) = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume.coerceIn(0f, 1f)) }

/** Speaks as the driver has it set. */
internal fun Speaker.use(preferences: Preferences) {
    onPhoneSpeaker = preferences.output == VoiceOutput.PhoneSpeaker
    volume = preferences.volume.gain
    voiceName = preferences.voiceName
}
