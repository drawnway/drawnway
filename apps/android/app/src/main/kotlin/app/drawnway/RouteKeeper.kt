package app.drawnway

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import app.drawnway.core.MapArea
import app.drawnway.core.RouteAreas
import app.drawnway.core.areaTiles
import app.drawnway.core.coveredMeters
import app.drawnway.core.routeAreas
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Whether the device reaches the internet now. */
internal fun Context.isOnline(): Boolean {
    val manager = getSystemService(ConnectivityManager::class.java) ?: return false
    val network = manager.activeNetwork ?: return false
    return manager.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
}

/**
 * Keeps the map along one route, at the tap of the driver and never by itself. The download is
 * [OfflineMaps]'s: this says which parts it is to make. Used from the main thread.
 */
internal class RouteKeeper(
    private val state: StateFlow<UiState>,
    private val maps: OfflineMaps,
    private val scope: CoroutineScope,
    private val main: CoroutineDispatcher,
    private val compute: CoroutineDispatcher,
    private val online: () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Downloads what is missing of the route's map, or downloads an old map again. So is that of a line [changed] since. */
    fun keep(
        route: LoadedRoute,
        changed: Boolean = false,
    ) {
        val id = route.id ?: return
        if (route.line.isEmpty() || route.toPlace != null) return
        val claim = maps.claim(id) ?: return
        val parts = state.value.maps.filter { it.route?.routeId == id }
        // A part made for other map addresses is made again by the download itself.
        val old = parts.isNotEmpty() && (changed || (parts.all(OfflineArea::current) && parts.any { it.isOld(clock()) }))
        when {
            !old -> scope.launch(main) { download(route, id, claim, replace = false) }

            // The old map goes first, so with no network it is left as it is.
            !online() -> maps.fail(Problem.MapDownload)

            else -> replace(route, id, claim)
        }
    }

    private fun replace(
        route: LoadedRoute,
        id: String,
        claim: DownloadPlace.Claim,
    ) {
        val then = {
            maps.clearUnused {
                if (maps.holds(claim)) scope.launch(main) { download(route, id, claim, replace = true) }
            }
        }
        // The answer may come late, when the driver has already asked for the same map again.
        val failed = { if (maps.holds(claim)) maps.fail(Problem.MapDownload) }
        maps.kept.delete(then, failed) { _, mark -> mark?.route?.routeId == id }
    }

    /** Removes the map of a route that is gone from the library. */
    fun forget(routeId: String) {
        maps.cancel(routeId)
        maps.kept.delete { _, mark -> mark?.route?.routeId == routeId }
    }

    private suspend fun download(
        route: LoadedRoute,
        id: String,
        claim: DownloadPlace.Claim,
        /** The parts of the route were just removed: the list on screen may still hold them. */
        replace: Boolean,
    ) {
        val zooms = MIN_ZOOM.toUByte() to MAX_ZOOM.toUByte()
        // A long route takes a while to cut, so not on the thread that draws.
        val cut =
            withContext(compute) {
                routeAreas(route.line, ROUTE_MARGIN_M, zooms.first, zooms.second, MAX_TILES_PER_ROUTE_PART.toULong())
            }
        val done =
            state.value.maps
                .filter { !replace && it.current && it.route?.routeId == id }
                .mapTo(HashSet(), OfflineArea::area)
        val heavy = maps.tooHeavy
        val plan =
            withContext(compute) {
                planRoute(
                    cut,
                    done,
                    heavy,
                    tiles = { areaTiles(it, zooms.first, zooms.second) },
                    covered = { coveredMeters(route.line, it) },
                )
            }
        if (!maps.holds(claim)) return
        val now = clock()
        val marks =
            plan.map { part ->
                val piece = RoutePiece(id, now, part.coveredMeters, route.lengthMeters, part.whole)
                KeptMark(route.title.orEmpty().take(MAX_MAP_NAME), part.area, maps.source, done = false, piece)
            }
        when {
            marks.isNotEmpty() -> maps.run(Batch(marks, ofRoute = true))

            // Nothing left to ask for. That is good news only when some of it is on the device.
            cut.areas.any { it in done } -> maps.settle(keptNote(cut, done))

            else -> maps.fail(if (cut.areas.isEmpty()) Problem.MapDownload else Problem.MapTooLarge)
        }
    }

    private fun keptNote(
        cut: RouteAreas,
        done: Set<MapArea>,
    ): Note = if (cut.complete && done.containsAll(cut.areas)) Note.MapKept else Note.MapKeptPartly
}
