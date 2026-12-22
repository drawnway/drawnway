package app.drawnway

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * The language prompts are spoken in, and whether it has a voice. The language changes on the
 * main thread and the speech engine reports on its own, so both go through one lock: a report
 * about the language before never lands on the one chosen now.
 */
internal class VoiceWatch(
    private val state: MutableStateFlow<UiState>,
    tag: String,
) {
    private val lock = Any()
    private var tag = tag

    /** The language tag the core was last told to speak. */
    val spoken: String get() = synchronized(lock) { tag }

    /** Takes a new language. False when it is the one already spoken. */
    fun speak(next: String): Boolean =
        synchronized(lock) {
            if (next == tag) return false
            tag = next
            state.update { it.copy(voiceMissing = false) }
            true
        }

    /** The engine had a voice for a prompt in [promptTag], or had none. */
    fun report(
        promptTag: String,
        missing: Boolean,
    ) {
        synchronized(lock) {
            // The core speaks the closest language it has, so the two tags are compared as it reads them.
            if (coreLanguage(promptTag) == coreLanguage(tag)) {
                state.update { if (it.voiceMissing == missing) it else it.copy(voiceMissing = missing) }
            }
        }
    }
}
