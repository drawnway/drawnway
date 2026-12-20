package app.drawnway.nav

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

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
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes)
        .build()

    private val lock = Any()
    private var ready = false
    private var failed = false
    private var waiting: Triple<ULong, String, String>? = null

    private val engine: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        val next = synchronized(lock) {
            ready = status == TextToSpeech.SUCCESS
            failed = !ready
            waiting.also { waiting = null }
        }
        if (ready) configure()
        next?.let { (id, text, tag) -> speak(id, text, tag) }
    }

    private fun configure() {
        engine.setAudioAttributes(attributes)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) = Unit

            override fun onDone(utteranceId: String) = finish(utteranceId, true)

            @Deprecated("Replaced by the overload with an error code, which calls this one.")
            override fun onError(utteranceId: String) = finish(utteranceId, false)

            // The core asked for the stop, so it is not waiting for an answer.
            override fun onStop(utteranceId: String, interrupted: Boolean) {
                audio.abandonAudioFocusRequest(focus)
            }
        })
    }

    private fun finish(utteranceId: String, succeeded: Boolean) {
        audio.abandonAudioFocusRequest(focus)
        utteranceId.toULongOrNull()?.let { onFinished(it, succeeded) }
    }

    fun speak(id: ULong, text: String, languageTag: String) {
        synchronized(lock) {
            if (failed) {
                onFinished(id, false)
                return
            }
            if (!ready) {
                // The engine is still starting. Keep only the newest request.
                waiting?.let { onFinished(it.first, false) }
                waiting = Triple(id, text, languageTag)
                return
            }
        }
        val language = engine.setLanguage(Locale.forLanguageTag(languageTag))
        if (language == TextToSpeech.LANG_MISSING_DATA || language == TextToSpeech.LANG_NOT_SUPPORTED) {
            // A voice of another language would read this text as nonsense. Stay silent.
            onVoiceMissing()
            onFinished(id, false)
            return
        }
        audio.requestAudioFocus(focus)
        val result = engine.speak(text, TextToSpeech.QUEUE_FLUSH, Bundle(), id.toString())
        if (result != TextToSpeech.SUCCESS) {
            audio.abandonAudioFocusRequest(focus)
            onFinished(id, false)
        }
    }

    /** Stops the current utterance. The id is unused: only one utterance plays at a time. */
    fun stop() {
        if (synchronized(lock) { ready }) engine.stop()
    }

    fun close() {
        engine.stop()
        engine.shutdown()
        audio.abandonAudioFocusRequest(focus)
    }
}
