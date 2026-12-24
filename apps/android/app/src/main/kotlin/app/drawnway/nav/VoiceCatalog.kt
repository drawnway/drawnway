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

/** Kept for the country of the device, when it has that many. */
private const val HOME_CHOICES = VOICE_CHOICES / 2
private const val LISTEN_LIMIT_MS = 6_000L

/** Counted aloud to hear a voice: every engine reads digits, in every language. */
private const val LISTEN_TEXT = "1, 2, 3, 4, 5"

/**
 * One voice of the speech engine. The engine fetches one that is not on the device when it is
 * picked. [tone] is how the voice sounds, when it could be heard. [country] is the code of the
 * country it speaks like, empty when the engine does not say.
 */
data class VoiceOption(
    val name: String,
    val installed: Boolean,
    val tone: VoiceTone? = null,
    val country: String = "",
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
}

/**
 * The voices to offer out of [voices]: a language is spoken in many countries, and the first
 * ones of the list may all be of the same. The country of the device, [home], comes first with
 * up to half of the places. The others then take one place each in turn. The voice in use,
 * [kept], is always there. Voices of one country stay together.
 */
internal fun <T> offeredVoices(
    voices: List<T>,
    home: String,
    kept: (T) -> Boolean,
    country: (T) -> String,
): List<T> {
    val groups =
        voices
            .groupBy { country(it).uppercase(Locale.ROOT) }
            .toList()
            .sortedWith(compareBy({ (code, _) -> !code.equals(home, ignoreCase = true) }, { (code, _) -> code }))
    val turns =
        groups.flatMap { (code, group) ->
            val ahead = if (code.equals(home, ignoreCase = true)) HOME_CHOICES else 0
            group.mapIndexed { index, voice -> voice to (index - ahead).coerceAtLeast(-1) }
        }
    val offered =
        turns
            .sortedWith(compareBy({ (voice, _) -> !kept(voice) }, { (_, turn) -> turn }))
            .take(VOICE_CHOICES)
            .mapTo(HashSet()) { (voice, _) -> voice }
    return groups.flatMap { (_, group) -> group }.filter { it in offered }
}

/** The name of a country in the language of the screen. Null when there is none to show. */
internal fun accentName(
    country: String,
    shown: Locale,
): String? {
    if (country.isEmpty()) return null
    // A code that is not one gives a locale with no country, never an error.
    val name = Locale.forLanguageTag("und-$country").getDisplayCountry(shown)
    return name.takeIf { it.isNotEmpty() && !it.equals(country, ignoreCase = true) }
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

    /**
     * The voices of [languageTag] to offer on a device of the country [home], with the one [inUse].
     * Reads files and works on sound: not for the main thread.
     */
    suspend fun list(
        languageTag: String,
        home: String,
        inUse: String?,
    ): List<VoiceOption> {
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
            val offered = offeredVoices(engine.offlineVoices(languageTag), home, { it.name == inUse }) { it.locale.country }
            return offered.map { voice ->
                val installed = voice.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true
                // A voice that is not on the device would be read by another one.
                val tone = if (installed) heard[voice.name] ?: listen(engine, voice, finished) else null
                VoiceOption(voice.name, installed, tone, voice.locale.country)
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
