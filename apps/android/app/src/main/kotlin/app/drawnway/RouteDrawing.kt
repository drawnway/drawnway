package app.drawnway

import android.util.Log
import app.drawnway.core.AvoidedStreet
import app.drawnway.core.CoreException
import app.drawnway.core.MapArea
import app.drawnway.core.Point
import app.drawnway.core.RouteOptions
import app.drawnway.core.roadLeg
import app.drawnway.core.roadLegRequest
import app.drawnway.nav.RoadService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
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
    /** Opens a route file and keeps it, and says so, on the main thread, only once it is kept. */
    private val open: (file: ByteArray, onKept: () -> Unit) -> Unit,
    /** The part of the world the map showed last, where drawing starts. */
    val startArea: () -> MapArea? = { null },
) {
    private val _drawing = MutableStateFlow<Drawing?>(null)

    /** Null while nothing is being drawn. */
    val drawing = _drawing.asStateFlow()

    private var solving: Job? = null

    fun start() {
        _drawing.value = Drawing()
    }

    fun close() {
        solving?.cancel()
        _drawing.value = null
    }

    fun edit(change: (Drawing) -> Drawing) {
        _drawing.update { it?.let(change) }
        if (solving?.isActive == true) return
        solving = scope.launch(main) { solve() }
    }

    /** Keeps the line under [name] in the library and opens it. Until it is kept the drawing stays. */
    fun save(name: String) {
        val drawn = _drawing.value ?: return
        val line = drawn.trace.line()
        val clean = cleanName(name) ?: return
        if (drawn.waiting || line.size < 2) return
        open(drawnGpx(clean, line), ::close)
    }

    private suspend fun solve() {
        while (true) {
            val leg = _drawing.value?.pending() ?: return
            val line = byRoad(leg.from, leg.to)
            _drawing.update { it?.solved(leg.id, line) }
        }
    }
}

/** Asks the route service for one leg, through the same pacing as every other request to it. */
internal fun roadLegs(
    service: RoadService,
    options: () -> RouteOptions,
    /** The roads the driver keeps every calculated route off. */
    kept: () -> List<Point>,
    streets: () -> List<AvoidedStreet>,
    /** Keeps a request off all the driver refuses. */
    off: (String) -> String,
    compute: CoroutineDispatcher,
): suspend (Point, Point) -> List<Point>? =
    { from, to ->
        try {
            val avoided = spotsToAvoid(emptyList(), kept(), listOf(from, to))
            val away = streetsNear(streets(), emptyList(), listOf(from, to))
            val answer = service.route(off(roadLegRequest(from, to, options(), avoided, away)))
            answer.bytes?.let { bytes -> withContext(compute) { roadLeg(bytes.direct()) } }?.takeIf { it.size >= 2 }
        } catch (e: CoreException) {
            // The class only: the message can hold the points asked about.
            Log.w(TAG, "A leg has no road (${e.javaClass.simpleName})")
            null
        }
    }
