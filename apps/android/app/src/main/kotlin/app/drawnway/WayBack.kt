package app.drawnway

import android.util.Log
import app.drawnway.core.AvoidedStreet
import app.drawnway.core.Core
import app.drawnway.core.CoreException
import app.drawnway.core.Point
import app.drawnway.core.RouteOptions
import app.drawnway.core.Update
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

/** Why a tap on "Way back" drew nothing. */
enum class WayBackProblem { NoConnection, NoWay }

/**
 * The path back to the route the driver asked for. Whether it is shown is the core's word, in
 * the drive view: a path held here after the core let it go is not drawn.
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
)

/** Asks for a way back once for each tap, and never on its own. Used from the main thread. */
internal class WayBack(
    private val scope: CoroutineScope,
    private val main: CoroutineDispatcher,
    private val core: WayBackCore,
    private val route: suspend (String) -> RoadAnswer,
) {
    private val _shown = MutableStateFlow(WayBackShown())
    val shown: StateFlow<WayBackShown> = _shown.asStateFlow()

    fun ask() {
        if (_shown.value.asking) return
        _shown.update { it.copy(asking = true, problem = null) }
        scope.launch(main) {
            val answered = answerToTap()
            _shown.value = answered
        }
    }

    fun dismiss() {
        _shown.update { it.copy(problem = null) }
    }

    private suspend fun answerToTap(): WayBackShown {
        val body = core.request() ?: return WayBackShown()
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

/** What the core is asked with, read at the tap. */
internal class WayBackChoices(
    val options: RouteOptions,
    /** The roads the driver keeps every calculated route off, the nearest first. */
    val avoided: List<Point>,
    /** The streets kept off by name. */
    val streets: List<AvoidedStreet>,
)

internal fun nativeWayBackCore(
    core: () -> Core?,
    thread: CoroutineDispatcher,
    clock: () -> ULong,
    choices: () -> WayBackChoices,
    /** Takes what the core answered besides the path. */
    handOn: (Update) -> Unit,
): WayBackCore =
    WayBackCore(
        request = {
            val chosen = choices()
            withContext(thread) { quietly { core()?.wayBackRequest(chosen.options, chosen.avoided, chosen.streets) } }
        },
        take = { bytes ->
            val taken = withContext(thread) { quietly { core()?.takeWayBack(bytes.direct(), clock()) } }
            taken?.let { handOn(it.update) }
            taken?.path.orEmpty()
        },
    )

private fun <T> quietly(call: () -> T): T? =
    try {
        call()
    } catch (e: CoreException) {
        // The class only: the message can hold the points asked about.
        Log.w(TAG, "No way back (${e.javaClass.simpleName})")
        null
    }
