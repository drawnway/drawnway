package app.drawnway

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** What the shell itself tells the driver, and what the driver answers with "not now". */
internal class Told(
    private val state: MutableStateFlow<UiState>,
) {
    fun tell(note: Note) = state.update { it.copy(note = note, problem = null) }

    /** Takes the offer of the last trip off the screen. It is made again the next time the app opens, while it is fresh. */
    fun putOffTrip() = state.update { it.copy(resumable = null) }
}
