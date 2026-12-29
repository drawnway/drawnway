package app.drawnway

import android.net.Uri
import android.util.Log
import app.drawnway.core.CoreException
import app.drawnway.core.JoinedRoute
import app.drawnway.core.Point
import app.drawnway.core.RouteHeights
import app.drawnway.core.cutRoute
import app.drawnway.core.isRoadRouteFile
import app.drawnway.core.joinRoutes
import app.drawnway.core.routeDistanceAt
import app.drawnway.core.routeInfo
import app.drawnway.core.routesShareEnds
import app.drawnway.nav.RoadService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

private const val TAG = "RouteTools"

/** How many of the newest routes are looked at for a calculated way between the same ends. */
private const val TWIN_CANDIDATES = 40

/** The screen over the map that works on saved routes. */
sealed interface ToolScreen {
    data class Cut(
        val id: String,
    ) : ToolScreen

    data class PickJoin(
        val first: String,
    ) : ToolScreen

    data class Join(
        val first: String,
        val second: String,
    ) : ToolScreen

    data class PickCompare(
        val first: String,
    ) : ToolScreen

    data class Compare(
        val first: String,
        val second: String,
    ) : ToolScreen
}

/** A saved route as the screens of the tools draw it. */
class RouteLine(
    val entry: SavedRoute,
    val bytes: ByteArray,
    val points: List<Point>,
    /** How far each of [points] is from the start. */
    val along: List<Double>,
    val lengthMeters: Double,
)

/** Why a route was not cut in two. */
enum class CutProblem {
    /** Too near an end. */
    Place,

    /** The parts could not be kept, and none was. */
    Storage,
}

/** What the screen can ask of the tools. */
class RouteToolActions(
    val screen: StateFlow<ToolScreen?> = MutableStateFlow(null),
    val show: (ToolScreen?) -> Unit = {},
    val progress: StateFlow<BringProgress?> = MutableStateFlow(null),
    val stopBringing: () -> Unit = {},
    val folder: suspend (Uri) -> PickedFolder? = { null },
    /** Brings files in, into a folder of the list or into none. */
    val bring: (List<Uri>, String?) -> Unit = { _, _ -> },
    val line: suspend (String) -> RouteLine? = { null },
    val distanceAt: suspend (ByteArray, Point) -> Double? = { _, _ -> null },
    /** Keeps the two parts as new routes under these names. Null when both were kept. */
    val cut: suspend (RouteLine, Double, Pair<String, String>) -> CutProblem? = { _, _, _ -> null },
    val join: suspend (RouteLine, RouteLine) -> JoinedRoute? = { _, _ -> null },
    /** Keeps a joined route, in the folder of the first. */
    val keepJoined: suspend (ByteArray, String, InFolder?) -> Boolean = { _, _, _ -> false },
    /** What the services tell of one route, for the comparison. */
    val lookUp: suspend (RouteLine, Boolean) -> Looked = { _, _ -> Looked() },
    /** The id of a saved calculated way between the ends of the route of this id. */
    val calculatedTwin: suspend (String, List<SavedRoute>) -> String? = { _, _ -> null },
)

/**
 * Cuts, joins and compares saved routes. The routes it is given stay as they are: what comes of a
 * cut or a join is kept as new ones. Used from the main thread.
 */
internal class RouteTools(
    private val shelf: RouteShelf,
    private val loader: RouteLoader,
    many: ManyRoutes<Uri>,
    lookups: RouteLookups,
    private val compute: CoroutineDispatcher,
    /** The ids of the routes in the library now. */
    private val known: () -> Set<String>,
) {
    private val screen = MutableStateFlow<ToolScreen?>(null)

    val actions =
        RouteToolActions(
            screen = screen.asStateFlow(),
            show = { screen.value = it },
            progress = many.progress,
            stopBringing = { many.stop() },
            folder = loader::folderPicked,
            bring = { files, folder -> many.openFiles(files, folder) },
            line = ::line,
            distanceAt = { bytes, place -> fromCore { routeDistanceAt(bytes.direct(), place) } },
            cut = ::cut,
            join = { first, second -> fromCore { joinRoutes(first.bytes.direct(), second.bytes.direct()) } },
            keepJoined = { bytes, name, folder -> loader.restore(bytes, name, folder?.copy(stage = null)) },
            lookUp = lookups::of,
            calculatedTwin = ::calculatedTwin,
        )

    private suspend fun <T> fromCore(work: () -> T): T? =
        try {
            withContext(compute) { work() }
        } catch (e: CoreException) {
            Log.w(TAG, "A saved route could not be worked on (${e.javaClass.simpleName})")
            null
        }

    private suspend fun line(id: String): RouteLine? =
        shelf.inUse(id)?.let { (entry, bytes) ->
            fromCore { routeInfo(bytes.direct()) }?.let { RouteLine(entry, bytes, it.geometry, it.geometryAlongM, it.lengthM) }
        }

    private suspend fun cut(
        route: RouteLine,
        atMeters: Double,
        names: Pair<String, String>,
    ): CutProblem? {
        val parts = fromCore { cutRoute(route.bytes.direct(), atMeters) } ?: return CutProblem.Place
        val folder = route.entry.folder?.copy(stage = null)
        // Once begun both parts are kept: leaving the screen must not keep one alone.
        return withContext(NonCancellable) {
            val before = known()
            // The second part goes in first, so that the list, newest first, shows them in order.
            val second = loader.restored(parts.second, names.second, folder)
            val first = second?.let { loader.restored(parts.first, names.first, folder) }
            // Half a cut is not left behind, unless the driver already had that very route.
            if (first == null && second != null && second !in before) shelf.delete(second)
            if (first == null) CutProblem.Storage else null
        }
    }

    private suspend fun calculatedTwin(
        id: String,
        saved: List<SavedRoute>,
    ): String? {
        val own = shelf.bytes(id) ?: return null
        val others = saved.filter { it.id != id }.sortedByDescending { it.addedAtMillis }.take(TWIN_CANDIDATES)
        return others.firstOrNull { isCalculatedTwin(own, it.id) }?.id
    }

    private suspend fun isCalculatedTwin(
        own: ByteArray,
        other: String,
    ): Boolean {
        val bytes = shelf.bytes(other) ?: return false
        return fromCore { isRoadRouteFile(bytes.direct()) && routesShareEnds(own.direct(), bytes.direct()) } == true
    }
}

/** The tools over the routes of the library, with what the services tell of a route for the comparison. */
internal fun routeToolsOf(
    shelf: RouteShelf,
    loader: RouteLoader,
    manyRoutes: ManyRoutes<Uri>,
    roads: RoadService,
    heights: suspend (List<Point>) -> RouteHeights?,
    compute: CoroutineDispatcher,
    state: StateFlow<UiState>,
): RouteTools {
    val tolls = tollsOf({ query -> roads.beside(query, byTap = true).bytes }, compute) { state.value.preferences.ownTolls }
    return RouteTools(shelf, loader, manyRoutes, RouteLookups(roads, compute, heights, tolls), compute) {
        state.value.saved.mapTo(HashSet()) { it.id }
    }
}
