package app.drawnway

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The maps of saved routes, asked for from the list. */
internal class SavedRouteMaps(
    private val state: StateFlow<UiState>,
    private val scope: CoroutineScope,
    private val main: CoroutineDispatcher,
    private val keeper: RouteKeeper,
    private val open: (RouteSource) -> Unit,
    /** Asks again for the marks beside the open route. */
    private val refreshMarks: () -> Unit,
) {
    /**
     * Keeps the map along a route. The route is opened for it, which also has the cameras and
     * traffic lights beside it fetched and kept. One that [changed] is read again.
     */
    fun keep(
        id: String,
        changed: Boolean = false,
    ) {
        if (changed || state.value.route?.id != id) {
            open(RouteSource.Saved(id))
        } else if (state.value.roadMarks == null) {
            refreshMarks()
        }
        scope.launch(main) {
            state
                .first { it.phase != Phase.Loading }
                .route
                ?.takeIf { it.id == id }
                ?.let { keeper.keep(it, changed) }
        }
    }

    /** Deletes the map kept for a route. The route stays, and its map can be kept again. */
    fun drop(id: String) = keeper.forget(id)
}
