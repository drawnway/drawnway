package app.drawnway

import android.util.Log
import androidx.annotation.StringRes
import app.drawnway.core.AvoidedStreet
import app.drawnway.core.Core
import app.drawnway.core.CoreException
import app.drawnway.core.DriveState
import app.drawnway.core.KeptOff
import app.drawnway.core.Point
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RoadChoice
import app.drawnway.core.RouteOptions
import app.drawnway.core.Update
import app.drawnway.core.WayBackAnswer
import app.drawnway.core.WayBackMode
import app.drawnway.core.roadChoices
import app.drawnway.core.roadLeg
import app.drawnway.core.wayBackSparesALoop
import app.drawnway.nav.RoadAnswer
import app.drawnway.nav.RoadProblem
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "WayBack"

/** How long a second request may take, the pause between two requests included. */
private const val SECOND_ASK_MS = 4_000L

/** The most requests the first way back makes to keep off a spot: the driver is off the line meanwhile. */
private const val WAY_BACK_ROUNDS = 2

/** What is done when the driver leaves the route. */
enum class WayBackChoice(
    @StringRes val label: Int,
    internal val mode: WayBackMode,
) {
    Automatic(R.string.way_back_automatic, WayBackMode.AUTOMATIC),
    Ask(R.string.way_back_ask, WayBackMode.ASK),
    Never(R.string.way_back_never, WayBackMode.NEVER),
}

/** What is kept of the choice. It was a switch once: switched off, nothing was asked for. */
internal fun wayBackChoiceOf(
    kept: String?,
    default: WayBackChoice,
): WayBackChoice = if (kept == "false") WayBackChoice.Never else WayBackChoice.entries.firstOrNull { it.name == kept } ?: default

/** Off the route with nothing to follow back to it: the route is pointed at, with its distance. */
internal val DriveState.pointsBack: Boolean
    get() = offRoute && !wayBack

/** Why a tap on "Way back" gave nothing. */
enum class WayBackProblem { NoConnection, NoWay, ServiceError }

/**
 * The path back to the route. Whether it is shown is the core's word, in the drive view: a path
 * held here after the core let it go is not drawn.
 */
data class WayBackShown(
    val path: List<Point> = emptyList(),
    val asking: Boolean = false,
    val problem: WayBackProblem? = null,
    /** The refused places the way given still enters. */
    val entered: List<Entered> = emptyList(),
    /** No way kept off all that is refused, so this one may run along it, streets too. */
    val through: Boolean = false,
)

/** What the screen can do about the way back. */
class WayBackActions(
    val shown: StateFlow<WayBackShown> = MutableStateFlow(WayBackShown()),
    val ask: () -> Unit = {},
    val dismiss: () -> Unit = {},
)

/** The bodies to ask with, made at one moment: both leave from the same place. */
internal class WayBackRequest(
    /** Around all that is refused. */
    val around: String,
    /** With nothing kept off, or null when [around] keeps off nothing either. */
    val through: String? = null,
)

/** The path to draw, and whether it is the one asked for past a place. */
internal class WayBackTaken(
    val path: List<Point>,
    val past: Boolean,
)

/** An answer that can be taken, and what is told of it. */
private class WayBackGiven(
    val bytes: ByteArray,
    val entered: List<Entered>,
    val through: Boolean,
)

/** The calls into the core, on its own thread. */
internal class WayBackCore(
    /** What to send, or null when the driver is not off a route. Given a place of [loops], the line is joined past it. */
    val request: suspend (Double?) -> WayBackRequest?,
    /** The path to draw, empty when it is no longer wanted. */
    val take: suspend (ByteArray) -> List<Point>,
    /** How far along the line an answer meets it, when it then drives a loop to join it from behind. */
    val loops: suspend (ByteArray) -> Double? = { null },
    /** Whether the second answer is shorter by a loop. */
    val spares: suspend (ByteArray, ByteArray) -> Boolean = { _, _ -> false },
    /** The same with a second answer, asked for past a place of [loops]. The first is taken when that one is of no use by then. */
    val takeEither: suspend (ByteArray, ByteArray) -> WayBackTaken = { _, past -> WayBackTaken(take(past), past = true) },
    /** Tells that a request starts. The core counts them, and says when the next is due. */
    val asked: suspend () -> Unit = {},
    /** Tells that it gave nothing. */
    val failed: suspend () -> Unit = {},
    /** The answer to a request kept off what is refused, asked again when it goes past a spot all the same. */
    val around: suspend (String, suspend (String) -> RoadAnswer) -> RoadAnswer = { request, ask -> ask(request) },
    /** The refused places the path of an answer enters. */
    val entered: suspend (ByteArray) -> List<Entered> = { emptyList() },
    /** The driver is headed somewhere else for now: a calculated route is not asked for again. */
    val detouring: () -> Boolean = { false },
)

/** The same, with each request made [instead], as to a charger while [detouring] there. */
internal fun WayBackCore.goingTo(
    detouring: () -> Boolean,
    instead: suspend (WayBackRequest) -> WayBackRequest?,
): WayBackCore {
    val line = this
    return WayBackCore(
        request = { past -> line.request(past)?.let { instead(it) } },
        take = line.take,
        // A way to somewhere else does not join the line.
        loops = { bytes -> if (detouring()) null else line.loops(bytes) },
        spares = line.spares,
        takeEither = line.takeEither,
        asked = line.asked,
        failed = line.failed,
        around = line.around,
        entered = line.entered,
        detouring = detouring,
    )
}

/**
 * Asks for a way back, one request at a time: when the core says it is due, or on a tap. How
 * often is the core's to say. A calculated route is asked for again whole, by [reroute].
 * Used from the main thread.
 */
internal class WayBack(
    private val scope: CoroutineScope,
    private val main: CoroutineDispatcher,
    private val core: WayBackCore,
    /** The drive under way, with what the core wants asked. */
    private val drive: StateFlow<DriveState?> = MutableStateFlow(null),
    /** Puts a new route through the stops left, given how many, under the trip. Null when done. */
    private val reroute: suspend (Int) -> WayBackShown = { WayBackShown(problem = WayBackProblem.NoWay) },
    private val route: suspend (String) -> RoadAnswer,
) {
    private val _shown = MutableStateFlow(WayBackShown())
    val shown: StateFlow<WayBackShown> = _shown.asStateFlow()

    /** The driver tapped, before the request under way or during it: they are told how it ends. */
    private var awaited = false

    private var work: Job? = null

    /** The request whose answer is shown. One that was given up changes nothing any more. */
    private var turn = 0

    /** Asks by itself whenever the core says so, until [scope] ends. */
    fun follow() {
        scope.launch(main) { drive.collect { if (it?.wayBackDue == true) start(tapped = false) } }
    }

    fun ask() = start(tapped = true)

    /** Asks for the way to somewhere else than before: an answer still on its way would lead to the old place. */
    fun askAnew() {
        drop()
        ask()
    }

    /** Nobody waits for the way asked for any more. */
    fun drop() {
        if (!_shown.value.asking) return
        turn++
        work?.cancel()
        awaited = false
        // Nor does anything told of it before it was taken stay.
        _shown.update { it.copy(asking = false, entered = emptyList(), through = false) }
        scope.launch(main) { core.failed() }
    }

    fun dismiss() {
        _shown.update { it.copy(problem = null, entered = emptyList(), through = false) }
    }

    private fun start(tapped: Boolean) {
        val asking = _shown.value.asking
        awaited = tapped || (asking && awaited)
        if (asking) return
        _shown.update { it.copy(asking = true, problem = null, entered = emptyList(), through = false) }
        val mine = ++turn
        work =
            scope.launch(main) {
                var answered = WayBackShown()
                try {
                    answered = answer()
                } finally {
                    // Nobody waits for a request made by itself: what went wrong is told on a tap only.
                    if (mine == turn) _shown.value = if (awaited) answered else answered.copy(problem = null)
                }
            }
    }

    private suspend fun answer(): WayBackShown {
        core.asked()
        val now = drive.value
        val rerouting = now?.takeIf { it.reroutes && !core.detouring() }
        val answered = if (rerouting != null) reroute(rerouting.stopsLeft.toInt()) else pathBack()
        // A request that ends with nothing for the core to take is told to it, also when nobody needs it any more.
        val nothing = if (rerouting != null) answered.problem != null else answered.path.isEmpty()
        if (nothing) core.failed()
        return answered
    }

    /**
     * What is refused can close every way back: the line itself may run along it, when the driver
     * kept the route as it was drawn. Then the way goes through, and what it enters is named.
     */
    private suspend fun aroundOrThrough(
        request: WayBackRequest,
        around: RoadAnswer,
    ): Pair<RoadAnswer, Boolean> {
        val closed = around.problem == RoadProblem.NoWay || around.problem == RoadProblem.NoRoad
        return if (closed && request.through != null) route(request.through) to true else around to false
    }

    /**
     * A way that goes round the block to come to the line from behind is asked for once more, to join
     * it where it met it. Null when that gives none that is better, or gives it too late.
     */
    private suspend fun withNoLoop(first: WayBackGiven): WayBackGiven? {
        val past = core.loops(first.bytes) ?: return null
        // On its own, as the engine on the phone cannot be stopped: only the wait for it can.
        val asked = scope.async(main) { core.request(past)?.let { aroundOrThrough(it, route(it.around)) } }
        // The driver goes on meanwhile: the first way is worth more than a better one too late.
        val again =
            try {
                withTimeoutOrNull(SECOND_ASK_MS) { asked.await() }
            } finally {
                // Too late, or dropped with the first. Nothing to one that has answered.
                asked.cancel()
            }
        return again?.let { given(it) }?.takeIf { core.spares(first.bytes, it.bytes) && first.entered.containsAll(it.entered) }
    }

    private suspend fun given(answered: Pair<RoadAnswer, Boolean>): WayBackGiven? =
        answered.first.bytes?.let { WayBackGiven(it, core.entered(it), answered.second) }

    /** Null when the core has no use for it. */
    private suspend fun taken(first: WayBackGiven): WayBackShown? {
        val better = withNoLoop(first)
        // Named before the core guides along the path. The better one enters nothing else.
        _shown.update { it.copy(entered = first.entered, through = first.through) }
        val taken = better?.let { core.takeEither(first.bytes, it.bytes) } ?: WayBackTaken(core.take(first.bytes), past = false)
        val told = better?.takeIf { taken.past } ?: first
        return WayBackShown(path = taken.path, entered = told.entered, through = told.through).takeIf { it.path.isNotEmpty() }
    }

    private suspend fun pathBack(): WayBackShown {
        // Off the route with nowhere to go back to is a failure too: asked again at once it would be the same.
        val request = core.request(null) ?: return WayBackShown(problem = WayBackProblem.NoWay.takeIf { drive.value?.offRoute == true })
        val answered = aroundOrThrough(request, core.around(request.around, route))
        val answer = answered.first
        val shown = given(answered)?.let { taken(it) }
        return when {
            shown != null -> {
                shown
            }

            // Back on the route, or stopped, while the answer was on its way: nobody waits for it.
            core.request(null) == null -> {
                WayBackShown()
            }

            answer.problem == RoadProblem.Unreachable -> {
                WayBackShown(problem = WayBackProblem.NoConnection)
            }

            answer.problem == RoadProblem.Refused || answer.problem == RoadProblem.Nothing -> {
                WayBackShown(problem = WayBackProblem.ServiceError)
            }

            else -> {
                WayBackShown(problem = WayBackProblem.NoWay)
            }
        }
    }
}

/** What a request is made with, read when it is made. */
internal class WayBackChoices(
    val options: RouteOptions,
    /** All it keeps off: the roads and streets of the driver. Anything else to leave out goes in here. */
    val off: KeptOff,
    /** The list [off] was made from, to tell what of it a way still goes through. */
    val refused: List<RefusedEntry> = emptyList(),
)

internal fun UiState.wayBackChoices(): WayBackChoices {
    val entries = refusedNow()
    // With no point nothing more is kept off for a part. Its name makes the answer name the roads.
    val parts = entries.partsOfStreets().mapNotNull { it.name }.map { AvoidedStreet(it, emptyList(), emptyList()) }
    return WayBackChoices(preferences.routeOptions, KeptOff(entries.spots().map { it.point }, entries.wholeStreets() + parts), entries)
}

/** Keeps nothing off. A request with it asks for the names of the roads, by which an avoided street on the way is told. */
internal fun KeptOff.byNameOnly() = KeptOff(emptyList(), streets.map { AvoidedStreet(it.name, emptyList(), emptyList()) })

/** What the core reads of an answer that has a way back. */
internal class WayBackRead(
    val line: (ByteArray) -> List<Point>,
    /** The same way with the avoided streets it runs along, by the names of its roads. */
    val choice: (ByteArray, WayBackChoices) -> RoadChoice?,
)

private val nativeRead =
    WayBackRead(
        line = { bytes -> quietly { roadLeg(bytes.direct()) }.orEmpty() },
        choice = { bytes, asked ->
            val parts = asked.refused.partsOfStreets()
            quietly { roadChoices(bytes.direct(), "", emptyList(), asked.off.streets, asked.options, parts) }?.firstOrNull()
        },
    )

/** What the driver avoids on the way of an answer: the places by its line, and the streets by their names. */
internal fun OffRefused.enteredBy(
    answer: ByteArray,
    asked: WayBackChoices,
    read: WayBackRead = nativeRead,
): List<Entered> {
    val streets = asked.off.streets
    val byName = streets.isNotEmpty() || asked.refused.partsOfStreets().isNotEmpty()
    val choice = if (byName) read.choice(answer, asked) else null
    if (choice == null) return entered(read.line(answer))
    return (entered(read.line(answer)) + named(choice.refusedParts) + asked.refused.along(choice, streets)).distinct()
}

internal fun nativeWayBackCore(
    core: () -> Core?,
    thread: CoroutineDispatcher,
    clock: () -> ULong,
    choices: () -> WayBackChoices,
    /** Takes what the core answered besides the path. */
    handOn: (Update) -> Unit,
    offRefused: OffRefused,
    compute: CoroutineDispatcher = Dispatchers.Default,
): WayBackCore {
    val tell: suspend (Core.(ULong) -> Update) -> Unit = { call ->
        withContext(thread) { quietly { core()?.call(clock()) } }?.let(handOn)
    }
    val take: suspend (Core.(ULong) -> WayBackAnswer) -> WayBackTaken = { call ->
        val taken = withContext(thread) { quietly { core()?.call(clock()) } }
        taken?.let { handOn(it.update) }
        WayBackTaken(taken?.path.orEmpty(), past = taken?.past == true)
    }
    val request: (Double?) -> WayBackRequest? = { past ->
        val now = choices()
        val body = { off: KeptOff -> quietly { core()?.wayBackRequest(now.options, off, past) } }
        body(now.off)?.let { around ->
            val through = if (offRefused.keepsOff) body(now.off.byNameOnly()) else null
            WayBackRequest(offRefused.off(around), through)
        }
    }
    return WayBackCore(
        // In one turn of the thread of the core, so no position comes between the two.
        request = { past -> withContext(thread) { request(past) } },
        loops = { bytes -> withContext(thread) { quietly { core()?.wayBackLoops(bytes.direct()) } } },
        spares = { bytes, other -> withContext(compute) { quietly { wayBackSparesALoop(bytes.direct(), other.direct()) } == true } },
        take = { bytes -> take { now -> takeWayBack(bytes.direct(), now) }.path },
        takeEither = { bytes, past -> take { now -> takeEitherWayBack(bytes.direct(), past.direct(), now) } },
        asked = { tell { now -> wayBackAsked(now) } },
        failed = { tell { now -> wayBackFailed(now) } },
        around = { request, ask -> offRefused.route(request, WAY_BACK_ROUNDS, ask) },
        entered = { bytes -> withContext(compute) { offRefused.enteredBy(bytes, choices()) } },
    )
}

private fun <T> quietly(call: () -> T): T? =
    try {
        call()
    } catch (e: CoreException) {
        // The class only: the message can hold the points asked about.
        Log.w(TAG, "No way back (${e.javaClass.simpleName})")
        null
    }
