package app.drawnway

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

private const val FINAL_PROMPT_TIMEOUT_MS = 15_000L

/** Keeps the service alive for the last utterance even after the screen has unbound. */
internal class TripSpeech {
    private val current = MutableStateFlow<ULong?>(null)

    fun started(id: ULong) {
        current.value = id
    }

    fun finished(id: ULong) {
        // The core may already have issued another Speak in response to this completion.
        current.compareAndSet(id, null)
    }

    suspend fun awaitIdle() {
        // A speech engine that never calls back must not keep GPS foreground status forever.
        withTimeoutOrNull(FINAL_PROMPT_TIMEOUT_MS) { current.first { it == null } }
    }
}
