package app.drawnway

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.withContext

/**
 * Shows a route just read in place of the one being driven. Answers it only when the trip on
 * [under] is still the one: after a stop the preview is the driver's, and is not replaced.
 */
internal fun MutableStateFlow<UiState>.takeRouteUnderTrip(
    load: RouteLoad,
    under: LoadedRoute?,
): LoadedRoute? {
    val route = (load as? RouteLoad.Loaded)?.route ?: return null
    val before =
        getAndUpdate {
            if (it.isDriving(under)) it.copy(route = route, problem = null, roadMarks = null) else it
        }
    return route.takeIf { before.isDriving(under) }
}

private fun UiState.isDriving(route: LoadedRoute?): Boolean = phase == Phase.Driving && route != null && route.isStill(this.route)

/** Reads a calculated route off the main thread. */
internal fun RouteLoader.fetching(io: CoroutineDispatcher): suspend (ByteArray) -> RouteLoad =
    { gpx -> withContext(io) { load(RouteSource.Fetched(gpx, spare = true)) } }

/** Reads a new route and puts it under the trip, unless the trip ended meanwhile. */
internal class RouteSwap(
    private val state: MutableStateFlow<UiState>,
    private val load: suspend (ByteArray) -> RouteLoad,
    /** Tells the core to follow the route now shown, and whether it is one for a driver who left the route. */
    private val follow: (LoadedRoute, Boolean) -> Unit,
    private val reopen: (RouteSource.Saved) -> Unit,
    private val close: () -> Unit,
    /** Takes a route out of the library. */
    private val drop: (String) -> Unit,
) {
    /**
     * Ends even when nobody waits for it any more: the core follows the route from when it is read.
     * The trip takes it then too, and after the trip the core is given the one shown again.
     */
    suspend fun take(
        gpx: ByteArray,
        rerouted: Boolean,
    ): Boolean = withContext(NonCancellable) { swap(gpx, rerouted) }

    private suspend fun swap(
        gpx: ByteArray,
        rerouted: Boolean,
    ): Boolean {
        val before = state.value
        val read = load(gpx)
        val taken = state.takeRouteUnderTrip(read, before.route)
        if (taken != null) {
            follow(taken, rerouted)
        } else if (read is RouteLoad.Loaded) {
            discard(read.route, before.saved)
        }
        return taken != null
    }

    /** Reading a route hands it to the core, which must hold the one shown again. */
    private fun discard(
        unused: LoadedRoute,
        known: List<SavedRoute>,
    ) {
        val shown = state.value.route
        val id = shown?.id
        if (id != null) {
            reopen(RouteSource.Saved(id, shown.reversed, shown.corrected))
        } else if (shown != null) {
            close()
        }
        unused.id?.takeIf { new -> new != id && known.none { it.id == new } }?.let(drop)
    }
}
