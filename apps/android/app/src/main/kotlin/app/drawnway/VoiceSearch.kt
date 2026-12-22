package app.drawnway

import android.speech.SpeechRecognizer

/** What the microphone of the place search is doing, or how it ended. */
internal enum class VoiceSearchState { Idle, Listening, Denied, NoMatch, NoLanguage, Failed }

internal sealed interface VoiceSearchEvent {
    data object Started : VoiceSearchEvent

    /** The driver stopped it, typed instead, or left the screen. */
    data object Stopped : VoiceSearchEvent

    /** The microphone was not allowed. */
    data object Refused : VoiceSearchEvent

    data class Heard(
        val text: String?,
    ) : VoiceSearchEvent

    data class Error(
        val code: Int,
    ) : VoiceSearchEvent
}

/** What the recognizer says counts only while listening: what arrives after a stop is dropped. */
internal fun VoiceSearchState.after(event: VoiceSearchEvent): VoiceSearchState {
    val listening = this == VoiceSearchState.Listening
    return when (event) {
        VoiceSearchEvent.Started -> VoiceSearchState.Listening
        VoiceSearchEvent.Stopped -> if (listening) VoiceSearchState.Idle else this
        VoiceSearchEvent.Refused -> VoiceSearchState.Denied
        is VoiceSearchEvent.Heard -> if (listening) heardState(event.text) else this
        is VoiceSearchEvent.Error -> if (listening) errorState(event.code) else this
    }
}

private fun heardState(text: String?) = if (text == null) VoiceSearchState.NoMatch else VoiceSearchState.Idle

private fun errorState(code: Int): VoiceSearchState =
    when (code) {
        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> VoiceSearchState.NoMatch
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> VoiceSearchState.Denied
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> VoiceSearchState.NoLanguage
        else -> VoiceSearchState.Failed
    }

/** The first of what was heard that can be searched for. A text too long is not cut, it is refused. */
internal fun heardText(candidates: List<String>?): String? =
    candidates
        ?.firstOrNull { it.isNotBlank() }
        ?.trim()
        ?.takeIf { it.length <= MAX_PLACE_TEXT }

/** Whether a recognizer with these languages hears [tag]. Mandarin is told as "cmn" by some. */
internal fun hearsLanguage(
    tag: String,
    installed: List<String>,
): Boolean {
    val wanted = spokenLanguage(tag)
    return installed.any { spokenLanguage(it) == wanted }
}

private fun spokenLanguage(tag: String): String {
    val primary = tag.substringBefore('-').substringBefore('_').lowercase()
    return if (primary == "cmn") "zh" else primary
}
