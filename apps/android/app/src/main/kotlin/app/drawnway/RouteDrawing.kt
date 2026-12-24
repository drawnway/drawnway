package app.drawnway

import android.util.Log
import app.drawnway.core.CoreException
import app.drawnway.core.MapArea
import app.drawnway.core.PlannedRoute
import app.drawnway.core.Point
import app.drawnway.core.RouteHeights
import app.drawnway.core.heightsRequest
import app.drawnway.core.plannedRouteFile
import app.drawnway.core.roadLeg
import app.drawnway.core.roadLegRequest
import app.drawnway.core.routeHeights
import app.drawnway.nav.RoadService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "RouteDrawing"

/**
 * The route the driver is drawing, kept here so that it outlasts the screen. Legs are asked
 * for one at a time, and only those a tap made. Used from the main thread.
 */
internal class RouteDrawing(
    private val scope: CoroutineScope,
    private val main: CoroutineDispatcher,
    /** The line by road between two points, or null when there is none to be had. */
    private val byRoad: suspend (Point, Point) -> List<Point>?,
    private val files: DrawingFiles,
    /** The part of the world the map showed last, where drawing starts. */
    val startArea: () -> MapArea? = { null },
) {
    private val _drawing = MutableStateFlow<Drawing?>(null)

    /** Null while nothing is being drawn. */
    val drawing = _drawing.asStateFlow()

    private var solving: Job? = null
    private var saving: Job? = null

    /** The saved route being changed. Null for a new one. */
    private var from: Reopened? = null

    fun start() = show(Drawing(), from = null)

    /** Opens a saved route to change it. */
    fun change(id: String) {
        scope.launch(main) {
            val saved = files.reopen(id)
            if (saved == null) files.unreadable() else show(saved.drawing, saved)
        }
    }

    /** Shows a drawing made elsewhere, or the one a saved route was made [from]. */
    fun show(
        drawing: Drawing,
        from: Reopened? = null,
    ) {
        close()
        this.from = from
        _drawing.value = drawing
        edit { it }
    }

    fun close() {
        solving?.cancel()
        saving?.cancel()
        from = null
        _drawing.value = null
    }

    fun edit(change: (Drawing) -> Drawing) {
        _drawing.update { it?.let(change) }
        if (solving?.isActive == true) return
        solving = scope.launch(main) { solve() }
    }

    /** Keeps the route under [name] in the library and opens it. Until it is kept the drawing stays. */
    fun save(name: String) {
        val drawn = _drawing.value ?: return
        val clean = cleanName(name) ?: return
        if (drawn.waiting || drawn.trace.points.size < 2 || saving?.isActive == true) return
        val saved = from
        saving =
            scope.launch(main) {
                val gpx = files.write(drawn.trace.toPlan(clean), saved?.bytes)
                when {
                    gpx == null -> failed()
                    saved?.id == null -> files.open(gpx, ::close)
                    files.replace(saved.id, gpx, clean) -> close()
                    else -> failed()
                }
            }
    }

    private fun failed() = _drawing.update { it?.copy(saveFailed = true) }

    private suspend fun solve() {
        while (true) {
            val leg = _drawing.value?.pending() ?: return
            val line = byRoad(leg.from, leg.to)
            _drawing.update { it?.solved(leg.id, line) }
        }
    }
}

/** A saved route opened to be changed: its file, and its id when the change is to take its place. */
internal class Reopened(
    val drawing: Drawing,
    val bytes: ByteArray,
    val id: String?,
)

/** Where drawings are read from and kept. */
internal class DrawingFiles(
    /** Opens a route file and keeps it, and says so, on the main thread, only once it is kept. */
    val open: (file: ByteArray, onKept: () -> Unit) -> Unit,
    /** Writes the route file, keeping the notes of the file before it. Null when it cannot be one. */
    val write: suspend (PlannedRoute, before: ByteArray?) -> ByteArray?,
    val reopen: suspend (id: String) -> Reopened? = { null },
    /** Puts the file in the place of a saved route's and opens it. */
    val replace: suspend (id: String, file: ByteArray, name: String) -> Boolean = { _, _, _ -> false },
    /** Says that a saved route could not be opened to be changed. */
    val unreadable: () -> Unit = {},
)

/** The files of the app's own library. */
internal fun drawingFiles(
    state: MutableStateFlow<UiState>,
    loader: RouteLoader,
    compute: CoroutineDispatcher,
    open: (RouteSource, onKept: () -> Unit) -> Boolean,
    /** Opens a saved route and keeps the map along it. */
    keepOffline: (id: String) -> Unit,
) = DrawingFiles(
    open = { gpx, onKept -> open(RouteSource.Fetched(gpx), onKept) },
    write = { plan, before -> writePlan(plan, before, compute) },
    reopen = loader::reopen,
    replace = { id, file, name ->
        // A map kept along the old line is kept along the new one.
        val hadMap = state.value.maps.any { it.route?.routeId == id }
        loader.replace(id, file, name).also { replaced ->
            if (replaced && hadMap) {
                keepOffline(id)
            } else if (replaced) {
                open(RouteSource.Saved(id)) {}
            }
        }
    },
    unreadable = { state.update { it.copy(problem = Problem.BadFile) } },
)

/** The route file of a plan, written by the core. */
internal suspend fun writePlan(
    plan: PlannedRoute,
    before: ByteArray?,
    compute: CoroutineDispatcher,
): ByteArray? =
    try {
        withContext(compute) { plannedRouteFile(plan, before) }
    } catch (e: CoreException) {
        Log.w(TAG, "A drawing could not be written (${e.javaClass.simpleName})")
        null
    }

/** Asks how high the ground is along a line. Null when there is no answer to be had. */
internal fun lineHeights(
    service: RoadService,
    compute: CoroutineDispatcher,
): suspend (List<Point>) -> RouteHeights? =
    { line ->
        try {
            val request = withContext(compute) { heightsRequest(line) }
            service.heights(request).bytes?.let { withContext(compute) { routeHeights(it.direct()) } }
        } catch (e: CoreException) {
            Log.w(TAG, "A route has no heights (${e.javaClass.simpleName})")
            null
        }
    }

/** Asks the route service for one leg, through the same pacing as every other request to it. */
internal fun roadLegs(
    state: StateFlow<UiState>,
    service: RoadService,
    /** Keeps a request off all the driver refuses. */
    offRefused: OffRefused,
    compute: CoroutineDispatcher,
): suspend (Point, Point) -> List<Point>? =
    { from, to ->
        try {
            val now = state.value
            val refused = now.refusedNow()
            val avoided = spotsToAvoid(emptyList(), refused.spots().map { it.point }, listOf(from, to))
            val away = streetsNear(refused.wholeStreets(), emptyList(), listOf(from, to))
            val answer = service.route(offRefused.off(roadLegRequest(from, to, now.preferences.routeOptions, avoided, away)))
            answer.bytes?.let { bytes -> withContext(compute) { roadLeg(bytes.direct()) } }?.takeIf { it.size >= 2 }
        } catch (e: CoreException) {
            // The class only: the message can hold the points asked about.
            Log.w(TAG, "A leg has no road (${e.javaClass.simpleName})")
            null
        }
    }
