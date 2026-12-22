package app.drawnway.nav

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

private const val VOICE_CHOICES = 12
private const val LISTEN_LIMIT_MS = 6_000L

/** Counted aloud to hear a voice: every engine reads digits, in every language. */
private const val LISTEN_TEXT = "1, 2, 3, 4, 5"

/**
 * One voice of the speech engine. The engine fetches one that is not on the device when it is
 * picked. [tone] is how the voice sounds, when it could be heard.
 */
data class VoiceOption(
    val name: String,
    val installed: Boolean,
    val tone: VoiceTone? = null,
)

/** The voices of the engine that read [languageTag] with no network, in a steady order. */
internal fun TextToSpeech.offlineVoices(languageTag: String): List<Voice> {
    val locale = Locale.forLanguageTag(languageTag)
    // A dead engine has no list, and some engines throw while they start.
    val all = runCatching { voices }.getOrNull().orEmpty()
    return all
        .filter { voice ->
            !voice.isNetworkConnectionRequired &&
                voice.locale.language == locale.language &&
                (locale.country.isEmpty() || voice.locale.country.equals(locale.country, ignoreCase = true))
        }.sortedBy { it.name }
        .take(VOICE_CHOICES)
}

/**
 * Lists the voices the driver can pick from, and hears each one to tell a low voice from a
 * high one: the engine names its voices with codes and says nothing about how they sound.
 * It listens on a connection of its own, so the one that speaks is never held up.
 */
internal class VoiceCatalog(
    private val context: Context,
) {
    /** What was heard, by the engine's name for the voice. A voice does not change its tone. */
    private val heard = ConcurrentHashMap<String, VoiceTone>()

    /** Numbers the clips, so two listings at once never write to the same file. */
    private val clips = AtomicInteger()

    /** Reads files and works on sound: not for the main thread. */
    suspend fun list(languageTag: String): List<VoiceOption> {
        val engine = connectSpeech(context) ?: return emptyList()
        try {
            val finished = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
            engine.setOnUtteranceProgressListener(
                object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String) = Unit

                    override fun onDone(utteranceId: String) {
                        finished[utteranceId]?.complete(true)
                    }

                    @Deprecated("Replaced by the one that carries the error code, which calls this one")
                    override fun onError(utteranceId: String) {
                        finished[utteranceId]?.complete(false)
                    }
                },
            )
            return engine.offlineVoices(languageTag).map { voice ->
                val installed = voice.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true
                // A voice that is not on the device would be read by another one.
                val tone = if (installed) heard[voice.name] ?: listen(engine, voice, finished) else null
                VoiceOption(voice.name, installed, tone)
            }
        } finally {
            engine.shutdown()
        }
    }

    private suspend fun listen(
        engine: TextToSpeech,
        voice: Voice,
        finished: MutableMap<String, CompletableDeferred<Boolean>>,
    ): VoiceTone? {
        // The voice that stayed would be heard and kept under the name of this one.
        if (engine.setVoice(voice) != TextToSpeech.SUCCESS) return null
        // A file of its own: a listing given up meanwhile deletes only what it wrote.
        val clip = File(context.cacheDir, "voice-listen-${clips.incrementAndGet()}.wav")
        val done = CompletableDeferred<Boolean>()
        finished[voice.name] = done
        try {
            val asked = engine.synthesizeToFile(LISTEN_TEXT, Bundle(), clip, voice.name) == TextToSpeech.SUCCESS
            val written = asked && withTimeoutOrNull(LISTEN_LIMIT_MS) { done.await() } == true
            // What was not written in time would hold up the voices listened to after it.
            if (!written) engine.stop()
            val wave = if (written) runCatching { readWave(clip.readBytes()) }.getOrNull() else null
            val tone = wave?.let { toneOf(it.samples, it.rate) }
            if (tone != null) heard[voice.name] = tone
            return tone
        } finally {
            finished.remove(voice.name)
            clip.delete()
        }
    }
}
