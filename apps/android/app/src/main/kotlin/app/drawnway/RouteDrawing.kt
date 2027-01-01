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
import app.drawnway.core.roadLegTime
import app.drawnway.core.routeHeights
import app.drawnway.core.spotsToAvoid
import app.drawnway.nav.RoadService
import app.drawnway.nav.heights
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "RouteDrawing"

/** The drawing is kept this long after the last change, so that a row of taps writes it once. */
private const val DRAFT_AFTER_MS = 700L

/** Before the id of the route a draft was made from, when it is not to take its place. */
private const val COPY = "copy:"

/**
 * The route the driver is drawing, kept here so that it outlasts the screen. Legs are asked
 * for one at a time, and only those a tap made. Used from the main thread.
 */
internal class RouteDrawing(
    private val scope: CoroutineScope,
    private val main: CoroutineDispatcher,
    /** The line by road between two points, or null when there is none to be had. */
    private val byRoad: suspend (LegRequest) -> SolvedLeg?,
    private val files: DrawingFiles,
    /** Where the drawing waits for the app to be opened again, after the system closed it. */
    private val drafts: DrawingDrafts,
    /** The part of the world the map showed last, where drawing starts. */
    val startArea: () -> MapArea? = { null },
    /** The ways to drive a leg, the one the service prefers first. */
    private val waysOf: suspend (LegRequest) -> List<SolvedLeg>? = { emptyList() },
) {
    private val _drawing = MutableStateFlow<Drawing?>(null)

    /** Null while nothing is being drawn. */
    val drawing = _drawing.asStateFlow()

    private var solving: Job? = null
    private var saving: Job? = null
    private var comparing: Job? = null
    private var opening: Job? = null
    private var drafting: Job? = null

    /** The saved route being changed. Null for a new one. */
    private var from: Reopened? = null

    /** What the drawing on the screen asked for when it is left. */
    private var left: () -> Unit = {}

    fun start() = show(Drawing(), from = null)

    /** Opens a saved route to change it. */
    fun change(id: String) = reopen(id, reversed = false) { show(it.drawing, it) }

    /** Opens a saved route to put the way there before it. It becomes another route, and the saved one stays. */
    fun wayTo(
        id: String,
        reversed: Boolean,
        /** What to do when the drawing is left: brings back what it took the place of. */
        onLeave: () -> Unit = {},
    ) = reopen(id, reversed, onGone = onLeave) {
        show(it.drawing.copy(asksStart = true), it.asCopyOf(id))
        left = onLeave
    }

    private fun reopen(
        id: String,
        reversed: Boolean,
        /** With no drawing shown there is none to leave. */
        onGone: () -> Unit = {},
        show: (Reopened) -> Unit,
    ) {
        opening?.cancel()
        opening =
            scope.launch(main) {
                val saved = files.reopen(id, reversed)
                if (saved != null) {
                    show(saved)
                } else {
                    onGone()
                    files.unreadable()
                }
            }
    }

    /** Shows a drawing made elsewhere, or the one a saved route was made [from]. */
    fun show(
        drawing: Drawing,
        from: Reopened? = null,
    ) {
        stop()
        this.from = from
        _drawing.value = drawing
        edit { it }
    }

    /** Shows again what was being drawn when the app was closed under it, unless something is open by then. */
    fun restore() {
        opening =
            scope.launch(main) {
                val draft = drafts.read() ?: return@launch
                val copied = draft.from?.takeIf { it.startsWith(COPY) }?.removePrefix(COPY)
                val source =
                    if (copied != null) {
                        files.reopen(copied, false)?.asCopyOf(copied)
                    } else {
                        draft.from?.let { files.reopen(it, false) }?.takeIf { it.id == draft.from }
                    }
                if (_drawing.value == null) show(draft.drawing.copy(restored = true), source)
            }
    }

    /** Leaves the drawing. Something else that takes the screen has no use for what the drawing took the place of. */
    fun close(bringBack: Boolean = true) {
        val leave = left
        stop()
        if (bringBack) leave()
        scope.launch(main) { drafts.clear() }
    }

    private fun stop() {
        listOf(solving, saving, opening, drafting).forEach { it?.cancel() }
        from = null
        left = {}
        _drawing.value = null
    }

    /** Nothing changes while the route is being written: what was changed then would be lost. */
    fun edit(change: (Drawing) -> Drawing) {
        if (saving?.isActive == true) return
        _drawing.update { it?.let(change) }
        keepDraft()
        if (solving?.isActive == true) return
        solving = scope.launch(main) { solve() }
    }

    /** Asks again for the legs the service did not answer for. */
    fun askAgain() {
        if (_drawing.value?.unanswered == true) edit(Drawing::askedAgain)
    }

    /** Asks for the other ways to drive the leg that starts at the point [index]. */
    fun compareWays(index: Int) {
        val (asking, leg) = _drawing.value?.askingWays(index) ?: return
        _drawing.value = asking
        comparing?.cancel()
        comparing =
            scope.launch(main) {
                val ways = waysOf(leg)
                _drawing.update { it?.withWays(leg.id, ways) }
            }
    }

    /**
     * Keeps the route under [name] in the library and opens it, or under [unnamed] with no name typed.
     * Until it is kept the drawing stays.
     */
    fun save(
        name: String,
        unnamed: String,
    ) {
        val drawn = _drawing.value ?: return
        val clean = cleanName(name) ?: unnamed
        if (drawn.waiting || drawn.trace.points.size < 2 || saving?.isActive == true) return
        val saved = from
        if (saved?.id != null && drawn.trace == saved.drawing.trace && clean == saved.drawing.name) {
            close()
            return files.openSaved(saved.id)
        }
        saving =
            scope.launch(main) {
                val gpx = files.write(drawn.trace.toPlan(clean), saved?.bytes)
                when {
                    gpx == null -> failed()
                    saved?.id == null -> files.open(gpx) { if (_drawing.value?.trace === drawn.trace) close() }
                    files.replace(saved.id, gpx, clean) -> close()
                    else -> failed()
                }
            }
    }

    private fun keepDraft() {
        drafting?.cancel()
        drafting =
            scope.launch(main) {
                delay(DRAFT_AFTER_MS)
                _drawing.value?.let { drafts.write(it, from?.draftName) }
            }
    }

    private fun failed() = _drawing.update { it?.copy(saveFailed = true) }

    private suspend fun solve() {
        while (true) {
            val leg = _drawing.value?.pending() ?: return
            val answer = byRoad(leg)
            _drawing.update {
                it?.solved(leg.id, answer?.line?.ifEmpty { null }, answer?.seconds, unanswered = answer == SolvedLeg.NoAnswer)
            }
            keepDraft()
        }
    }
}

/** A saved route opened to be changed: its file, and its id when the change is to take its place. */
internal class Reopened(
    val drawing: Drawing,
    val bytes: ByteArray,
    val id: String?,
    /** What a draft of it is kept under, to find the file it was made from again. */
    val draftName: String? = id,
) {
    /** To be saved as another route, with the notes of this one. */
    fun asCopyOf(id: String) = Reopened(drawing, bytes, id = null, draftName = COPY + id)
}

/** Where drawings are read from and kept. */
internal class DrawingFiles(
    /** Opens a route file and keeps it, and says so, on the main thread, only once it is kept. */
    val open: (file: ByteArray, onKept: () -> Unit) -> Unit,
    /** Writes the route file, keeping the notes of the file before it. Null when it cannot be one. */
    val write: suspend (PlannedRoute, before: ByteArray?) -> ByteArray?,
    val reopen: suspend (id: String, reversed: Boolean) -> Reopened? = { _, _ -> null },
    /** Puts the file in the place of a saved route's and opens it. */
    val replace: suspend (id: String, file: ByteArray, name: String) -> Boolean = { _, _, _ -> false },
    /** Opens a saved route that was looked at and not changed. */
    val openSaved: (id: String) -> Unit = {},
    /** Says that a saved route could not be opened to be changed. */
    val unreadable: () -> Unit = {},
)

/** The files of the app's own library. */
internal fun drawingFiles(
    state: MutableStateFlow<UiState>,
    loader: RouteLoader,
    compute: CoroutineDispatcher,
    open: (RouteSource, onKept: () -> Unit) -> Boolean,
    /** Opens a saved route whose line was just changed. */
    replaced: suspend (id: String) -> Unit,
) = DrawingFiles(
    open = { gpx, onKept -> open(RouteSource.Fetched(gpx), onKept) },
    write = { plan, before -> writePlan(plan, before, compute) },
    reopen = loader::reopen,
    replace = { id, file, name -> loader.replace(id, file, name).also { if (it) replaced(id) } },
    openSaved = { id -> open(RouteSource.Saved(id)) {} },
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

/**
 * The road of a [leg]. One that leads onto a line already there is asked for with less and less:
 * that line may run beside the roads, or along a street the driver avoids, which leaves no way to
 * it. The route is checked once it is saved, and the driver is asked about such streets then.
 */
internal suspend fun <T : Any> legOrNearest(
    leg: LegRequest,
    /** Told whether to keep off all the driver refuses. */
    ask: suspend (LegRequest, Boolean) -> T?,
): T? {
    val road = ask(leg, true)
    if (road != null || leg.onto.isEmpty()) return road
    return ask(leg.copy(onto = emptyList()), true) ?: ask(leg, false) ?: ask(leg.copy(onto = emptyList()), false)
}

/** One leg along the roads, and how long it takes to drive where the service told. */
internal data class SolvedLeg(
    val line: List<Point>,
    val seconds: Double? = null,
) {
    companion object {
        /** The service was not reached, which says nothing of the roads there are. */
        val NoAnswer = SolvedLeg(emptyList())
    }
}

/** Asks the route service for one leg, through the same pacing as every other request to it. */
internal fun roadLegs(
    state: StateFlow<UiState>,
    service: RoadService,
    /** Keeps a request off all the driver refuses. */
    offRefused: OffRefused,
    compute: CoroutineDispatcher,
): suspend (LegRequest) -> SolvedLeg? {
    val ask: suspend (LegRequest, Boolean) -> SolvedLeg? = ask@{ leg, keepOff ->
        val now = state.value
        val refused = if (keepOff) now.refusedNow() else emptyList()
        val way = listOf(leg.from, leg.to)
        val avoided = spotsToAvoid(emptyList(), refused.spots().map { it.point }, way)
        val away = streetsNear(refused.wholeStreets(), emptyList(), way)
        val request = roadLegRequest(leg.from, leg.to, now.preferences.routeOptions, avoided, away, leg.onto)
        val answer = if (keepOff) offRefused.route(offRefused.off(request)) { service.route(it) } else service.route(request)
        if (answer.bytes == null && !answer.problem.isAnswer()) return@ask SolvedLeg.NoAnswer
        answer.bytes
            ?.let { bytes -> withContext(compute) { SolvedLeg(roadLeg(bytes.direct()), roadLegTime(bytes.direct())) } }
            ?.takeIf { it.line.size >= 2 }
    }
    return { leg ->
        try {
            legOrNearest(leg, ask)
        } catch (e: CoreException) {
            // The class only: the message can hold the points asked about.
            Log.w(TAG, "A leg has no road (${e.javaClass.simpleName})")
            null
        }
    }
}
