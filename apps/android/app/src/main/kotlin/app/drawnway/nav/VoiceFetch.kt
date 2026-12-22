package app.drawnway.nav

import android.content.Context
import android.speech.tts.TextToSpeech
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/** How often the engine is asked whether the voice arrived, and when the app stops asking. */
private const val FETCH_POLL_MS = 3_000L
private const val FETCH_LIMIT_MS = 10 * 60_000L

/** What the speech engine has for a language. */
internal enum class VoiceNeed {
    /** A voice is installed. */
    Ready,

    /** The engine has a voice for it that is not on the device yet, and fetches it by itself. */
    Download,

    /** The voice data is missing and the engine waits for its installer, which the menu opens. */
    Install,

    /** The engine has no voice for it at all, so there is nothing to wait for. */
    Unsupported,
}

/**
 * Reads what the engine answered when the language was chosen: [availability] is the result of
 * `setLanguage`, and [notInstalled] says the voice it picked still lacks its data.
 */
internal fun voiceNeed(
    availability: Int,
    notInstalled: Boolean,
): VoiceNeed =
    when {
        availability == TextToSpeech.LANG_NOT_SUPPORTED -> VoiceNeed.Unsupported

        // Only a voice marked this way is one the engine is known to be fetching. Saying a download
        // is going on for any missing data would show a note for one that never started.
        notInstalled -> VoiceNeed.Download

        availability == TextToSpeech.LANG_MISSING_DATA -> VoiceNeed.Install

        else -> VoiceNeed.Ready
    }

/**
 * Has the system speech engine fetch the voice of a language before the first trip needs it,
 * and says while that is going on. The engine downloads by itself once the language is chosen
 * and gives no progress, so all that is known is whether the voice is there yet.
 */
internal class VoiceFetch(
    private val context: Context,
    private val scope: CoroutineScope,
    private val main: CoroutineDispatcher,
    private val onChange: (downloading: Boolean) -> Unit,
) {
    private var fetching: Job? = null

    /** Asks for the voice of [languageTag] and watches until it is there. Called on the main thread. */
    fun fetch(languageTag: String) {
        fetching?.cancel()
        fetching =
            scope.launch(main) {
                // Its own connection: the one that speaks is not held up by this.
                val engine = connect() ?: return@launch
                try {
                    val locale = Locale.forLanguageTag(languageTag)
                    var waited = 0L
                    // Choosing the language is what makes the engine download its voice.
                    while (waited < FETCH_LIMIT_MS && need(engine, locale) == VoiceNeed.Download) {
                        onChange(true)
                        delay(FETCH_POLL_MS)
                        waited += FETCH_POLL_MS
                    }
                } finally {
                    onChange(false)
                    engine.shutdown()
                }
            }
    }

    private fun need(
        engine: TextToSpeech,
        locale: Locale,
    ): VoiceNeed {
        val availability = engine.setLanguage(locale)
        val notInstalled = engine.voice?.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) == true
        return voiceNeed(availability, notInstalled)
    }

    private suspend fun connect(): TextToSpeech? = connectSpeech(context)
}

/** The speech engine once it is ready, or null when the device has none that starts. */
internal suspend fun connectSpeech(context: Context): TextToSpeech? =
    suspendCancellableCoroutine { waiting ->
        val made = AtomicReference<TextToSpeech?>()
        val engine =
            TextToSpeech(context.applicationContext) { status ->
                val ready = made.get()?.takeIf { status == TextToSpeech.SUCCESS }
                if (ready == null) made.get()?.shutdown()
                if (waiting.isActive) waiting.resume(ready)
            }
        made.set(engine)
        waiting.invokeOnCancellation { engine.shutdown() }
    }
