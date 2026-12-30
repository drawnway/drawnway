package app.drawnway

import android.app.Application
import android.content.Context
import androidx.core.content.pm.ShortcutManagerCompat
import app.drawnway.core.Core
import app.drawnway.core.CoreException
import app.drawnway.core.Point
import app.drawnway.core.isRoadRouteFile
import app.drawnway.core.routeInfo
import app.drawnway.voice.NoteSounds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/** As far apart as two searches for one place end: two car parks near it, each up to 500 m to its own side. */
private const val SAME_PLACE_M = 1_000.0
private val NUMBER = Regex(""" \(\d+\)$""")

/** A route the driver searched for, and the road that tells it from the others there were. */
internal class Searched(
    val via: String?,
)

/** Whether [kept] is [name], or [name] with the number a second route of it got. */
internal fun isNumbered(
    name: String,
    kept: String,
): Boolean =
    kept.equals(name, ignoreCase = true) || NUMBER.find(kept)?.let { numbered(name, it.value).equals(kept, ignoreCase = true) } == true

/**
 * The saved routes that are earlier searches for the place [route] leads to. The new one takes their place in the list.
 * One the driver did something with is not among them: renamed, put in a folder, given stops or notes, or [settled].
 */
internal suspend fun List<SavedRoute>.earlierSearches(
    route: LoadedRoute,
    settled: Set<String>,
    /** Where the calculated route of an id ends. Null for any other route, and for one with notes. */
    endOf: suspend (String) -> Point?,
): List<SavedRoute> {
    val name = route.name?.let(::cleanName) ?: return emptyList()
    val end = route.line.lastOrNull() ?: return emptyList()
    return filter { it.id !in settled && !it.renamed && it.folder == null && it.stops == 0 }
        .filter { it.name?.let { kept -> isNumbered(name, kept) } == true }
        .filter { kept -> endOf(kept.id)?.let { metersBetween(it, end) <= SAME_PLACE_M } == true }
}

/** Where the route of a file ends, when it was calculated here and holds no note of the driver. */
internal fun searchedEnd(file: ByteArray): Point? =
    try {
        if (isRoadRouteFile(file.direct())) routeInfo(file.direct()).takeIf { it.notes.isEmpty() }?.geometry?.lastOrNull() else null
    } catch (_: CoreException) {
        null
    }

/** The routes something else leads to: a planned drive, a map kept for it, a trip to go on with, the screen or the home screen. */
internal fun UiState.settledRoutes(
    plans: List<PlannedDrive>,
    pinned: Set<String>,
): Set<String> =
    pinned + plans.mapNotNull { it.routeId } + maps.mapNotNull { it.route?.routeId } +
        listOfNotNull(mapRoute, resumable?.routeId, plan.asideId, route?.id)

/** The routes with a shortcut on the home screen. */
internal fun Context.pinnedRoutes(): Set<String> =
    ShortcutManagerCompat
        .getShortcuts(this, ShortcutManagerCompat.FLAG_MATCH_PINNED)
        .mapTo(HashSet()) { it.id.removePrefix(ROUTE_SHORTCUT) }

/** The reader of route files of the session, which knows what the driver did with the routes searched for before. */
internal fun Application.routeLoader(
    state: StateFlow<UiState>,
    scope: CoroutineScope,
    dispatchers: DriveDispatchers,
    shelf: RouteShelf,
    sounds: NoteSounds,
    plans: () -> List<PlannedDrive>,
    core: () -> Core?,
): RouteLoader {
    val endOf: suspend (String) -> Point? = { id -> shelf.bytes(id)?.let { withContext(dispatchers.compute) { searchedEnd(it) } } }
    val earlier: suspend (LoadedRoute) -> () -> List<SavedRoute> = { route ->
        val pinned = withContext(dispatchers.io) { pinnedRoutes() }
        val settled = { state.value.settledRoutes(plans(), pinned) }
        val found = state.value.saved.earlierSearches(route, settled(), endOf)
        // Asked again as they are about to go: a drive may have been planned on one while the files were read.
        val left = { settled().let { kept -> found.filter { it.id !in kept } } }
        left
    }
    return RouteLoader(contentResolver, scope, dispatchers, shelf, keptBy(sounds, state), earlier, core)
}
