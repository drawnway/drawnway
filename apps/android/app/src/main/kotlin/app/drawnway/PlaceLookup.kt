package app.drawnway

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * The search for the text on screen. Another text drops it together with its answer, so that
 * the list never belongs to what was typed before. Used from the main thread.
 */
@Stable
internal class PlaceLookup(
    private val scope: CoroutineScope,
) {
    var found by mutableStateOf<PlaceSearch?>(null)
        private set
    var searching by mutableStateOf(false)
        private set
    private var job: Job? = null

    fun clear() {
        job?.cancel()
        found = null
        searching = false
    }

    fun look(find: suspend () -> PlaceSearch) {
        clear()
        searching = true
        job =
            scope.launch {
                val answer = find()
                ensureActive()
                found = answer
                searching = false
            }
    }
}
