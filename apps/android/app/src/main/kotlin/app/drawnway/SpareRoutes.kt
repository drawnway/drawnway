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
    /** By their entry in the library, with what each came as once it is there. */
    private val spare = mutableMapOf<String, Came?>()
    private var watching: Job? = null

    fun add(id: String) {
        spare[id] = state.value.entry(id)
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
        for (id in needed) spare[id] = spare[id] ?: now.entry(id)
        for (id in left) {
            val came = spare.remove(id)
            if (came == null || now.entry(id) == came) drop(id)
        }
    }
}

/** The name a route came with, and that nobody has made it theirs. Many come with none, which is not the same as not being there yet. */
private data class Came(
    val name: String?,
    val spare: Boolean,
)

private fun UiState.entry(id: String): Came? = saved.firstOrNull { it.id == id }?.let { Came(it.name, it.spare) }

/** Whether the route [id] is open, on its way to be, put aside or offered to be driven on. */
private fun UiState.needs(id: String): Boolean = phase == Phase.Loading || route?.id == id || plan.asideId == id || resumable?.routeId == id

/** What the search may offer: no saved route while a stop is added, since one that opens ends the plan. */
internal fun UiState.forSearch(): UiState = if (plan.adding) copy(saved = emptyList()) else this
