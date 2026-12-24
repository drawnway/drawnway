package app.drawnway

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

/**
 * The routes a trip put in the library by itself, each in the place of the one before. None was
 * asked to be kept, so each goes once it is neither driven, shown nor to be taken up again. One the
 * driver has named since is theirs, and stays. Main thread.
 */
internal class SpareRoutes(
    private val state: StateFlow<UiState>,
    private val scope: CoroutineScope,
    private val drop: (String) -> Unit,
) {
    /** By their entry in the library, with the name each came with once it is known. */
    private val spare = mutableMapOf<String, String?>()
    private var watching: Job? = null

    fun add(id: String) {
        spare[id] = state.value.nameOf(id)
        if (watching?.isActive == true) return
        watching =
            scope.launch {
                state
                    .takeWhile {
                        clear(it)
                        spare.isNotEmpty()
                    }.collect {}
            }
    }

    private fun clear(now: UiState) {
        val (needed, left) = spare.keys.partition(now::needs)
        for (id in needed) spare[id] = spare[id] ?: now.nameOf(id)
        for (id in left) {
            val name = spare.remove(id)
            if (name == null || now.nameOf(id) == name) drop(id)
        }
    }
}

private fun UiState.nameOf(id: String): String? = saved.firstOrNull { it.id == id }?.name

/** Whether the route [id] is open, on its way to be, put aside or offered to be driven on. */
private fun UiState.needs(id: String): Boolean = phase == Phase.Loading || route?.id == id || plan.asideId == id || resumable?.routeId == id
