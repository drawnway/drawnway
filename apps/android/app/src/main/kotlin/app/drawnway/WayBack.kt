package app.drawnway

import android.util.Log
import androidx.annotation.StringRes
import app.drawnway.core.Core
import app.drawnway.core.CoreException
import app.drawnway.core.DriveState
import app.drawnway.core.KeptOff
import app.drawnway.core.Point
import app.drawnway.core.RouteOptions
import app.drawnway.core.Update
import app.drawnway.core.WayBackMode
import app.drawnway.nav.RoadAnswer
import app.drawnway.nav.RoadProblem
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "WayBack"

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
enum class WayBackProblem { NoConnection, NoWay }

/**
 * The path back to the route. Whether it is shown is the core's word, in the drive view: a path
 * held here after the core let it go is not drawn.
 */
data class WayBackShown(
    val path: List<Point> = emptyList(),
    val asking: Boolean = false,
    val problem: WayBackProblem? = null,
)

/** What the screen can do about the way back. */
class WayBackActions(
    val shown: StateFlow<WayBackShown> = MutableStateFlow(WayBackShown()),
    val ask: () -> Unit = {},
    val dismiss: () -> Unit = {},
)

/** The calls into the core, on its own thread. */
internal class WayBackCore(
    /** The body to send, or null when the driver is not off a route. */
    val request: suspend () -> String?,
    /** The path to draw, empty when it is no longer wanted. */
    val take: suspend (ByteArray) -> List<Point>,
    /** Tells that a request starts. The core counts them, and says when the next is due. */
    val asked: suspend () -> Unit = {},
    /** Tells that it gave nothing. */
    val failed: suspend () -> Unit = {},
)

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
    private val reroute: suspend (Int) -> WayBackProblem? = { WayBackProblem.NoWay },
    private val route: suspend (String) -> RoadAnswer,
) {
    private val _shown = MutableStateFlow(WayBackShown())
    val shown: StateFlow<WayBackShown> = _shown.asStateFlow()

    /** Asks by itself whenever the core says so, until [scope] ends. */
    fun follow() {
        scope.launch(main) { drive.collect { if (it?.wayBackDue == true) start(tapped = false) } }
    }

    fun ask() = start(tapped = true)

    fun dismiss() {
        _shown.update { it.copy(problem = null) }
    }

    private fun start(tapped: Boolean) {
        if (_shown.value.asking) return
        _shown.update { it.copy(asking = true, problem = null) }
        scope.launch(main) {
            var answered = WayBackShown()
            try {
                answered = answer()
            } finally {
                // Nobody waits for a request made by itself: what went wrong is told on a tap only.
                _shown.value = if (tapped) answered else answered.copy(problem = null)
            }
        }
    }

    private suspend fun answer(): WayBackShown {
        core.asked()
        val now = drive.value
        val answered =
            if (now?.reroutes == true) {
                WayBackShown(problem = reroute(now.stopsLeft.toInt()))
            } else {
                pathBack()
            }
        if (answered.problem != null) core.failed()
        return answered
    }

    private suspend fun pathBack(): WayBackShown {
        // Off the route with nowhere to go back to is a failure too: asked again at once it would be the same.
        val body = core.request() ?: return WayBackShown(problem = WayBackProblem.NoWay.takeIf { drive.value?.offRoute == true })
        val answer = route(body)
        val path = answer.bytes?.let { core.take(it) }.orEmpty()
        return when {
            path.isNotEmpty() -> WayBackShown(path = path)

            // Back on the route, or stopped, while the answer was on its way: nobody waits for it.
            core.request() == null -> WayBackShown()

            answer.problem == RoadProblem.Unreachable -> WayBackShown(problem = WayBackProblem.NoConnection)

            else -> WayBackShown(problem = WayBackProblem.NoWay)
        }
    }
}

/** What a request is made with, read when it is made. */
internal class WayBackChoices(
    val options: RouteOptions,
    /** All it keeps off: the roads and streets of the driver. Anything else to leave out goes in here. */
    val off: KeptOff,
)

internal fun UiState.wayBackChoices(): WayBackChoices =
    WayBackChoices(preferences.routeOptions, KeptOff(keptAvoided.map { it.point }, keptStreets))

internal fun nativeWayBackCore(
    core: () -> Core?,
    thread: CoroutineDispatcher,
    clock: () -> ULong,
    choices: () -> WayBackChoices,
    /** Takes what the core answered besides the path. */
    handOn: (Update) -> Unit,
): WayBackCore {
    val tell: suspend (Core.(ULong) -> Update) -> Unit = { call ->
        withContext(thread) { quietly { core()?.call(clock()) } }?.let(handOn)
    }
    return WayBackCore(
        request = {
            val chosen = choices()
            withContext(thread) { quietly { core()?.wayBackRequest(chosen.options, chosen.off) } }
        },
        take = { bytes ->
            val taken = withContext(thread) { quietly { core()?.takeWayBack(bytes.direct(), clock()) } }
            taken?.let { handOn(it.update) }
            taken?.path.orEmpty()
        },
        asked = { tell { now -> wayBackAsked(now) } },
        failed = { tell { now -> wayBackFailed(now) } },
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
