package app.drawnway

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate

/**
 * Shows a route just read in place of the one being driven. Answers the route when the trip
 * is still under way, so that the core is told to follow it. A trip stopped meanwhile shows
 * the new route too: it is the one the core now holds.
 */
internal fun MutableStateFlow<UiState>.takeRouteUnderTrip(load: RouteLoad): LoadedRoute? {
    val route = (load as? RouteLoad.Loaded)?.route ?: return null
    val before =
        getAndUpdate {
            if (it.phase == Phase.Driving || it.phase == Phase.Ready) it.copy(route = route, problem = null, roadMarks = null) else it
        }
    return route.takeIf { before.phase == Phase.Driving }
}
