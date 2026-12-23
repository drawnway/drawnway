package app.drawnway

import app.drawnway.core.CoreException
import app.drawnway.core.RouteCheck
import app.drawnway.core.RouteOptions
import app.drawnway.core.RouteProblem
import app.drawnway.core.routeCheck
import app.drawnway.core.routeCheckRequest
import app.drawnway.core.routeFix
import app.drawnway.core.routeFixRequest
import app.drawnway.nav.RoadAnswer
import app.drawnway.nav.RoadProblem
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the routing service is being asked for. */
enum class CheckWork { Checking, Fixing }

/** Why the last tap gave nothing. */
enum class CheckFailure { Offline, Unreachable, Refused, NotChecked, NotFixed }

/** The check of the open route against the map. Kept in memory, for one route at a time. */
data class RouteCheckState(
    /** The route all of this is about. What was found on another route is never shown. */
    val route: LoadedRoute? = null,
    val busy: CheckWork? = null,
    val check: RouteCheck? = null,
    /** The problems the driver chose to drive as drawn. */
    val kept: Set<RouteProblem> = emptySet(),
    val failure: CheckFailure? = null,
    /** The problem the map was asked to show. */
    val focus: RouteProblem? = null,
) {
    val problems: List<RouteProblem> get() = check?.problems?.filterNot { it in kept }.orEmpty()

    /** This, when it is about [shown], and nothing otherwise. */
    fun of(shown: LoadedRoute?): RouteCheckState = if (route != null && route.isStill(shown)) this else RouteCheckState()
}

/**
 * Whether a route can be held against the map: a kept one with a line that did not come from
 * the router, which already follows the roads.
 */
internal fun LoadedRoute.canBeChecked(): Boolean = !calculated && toPlace == null && id != null

/** What the core does with a route file for a check. */
internal interface CheckCore {
    suspend fun request(
        file: ByteArray,
        reversed: Boolean,
    ): String

    suspend fun read(
        file: ByteArray,
        reversed: Boolean,
        answer: ByteArray,
    ): RouteCheck

    suspend fun fixRequest(
        file: ByteArray,
        reversed: Boolean,
        problem: RouteProblem,
        options: RouteOptions,
    ): String

    suspend fun fix(
        file: ByteArray,
        reversed: Boolean,
        problem: RouteProblem,
        answer: ByteArray,
        name: String,
    ): ByteArray
}

/** The core's own functions. They need no loaded route, so they stay off the trip's thread. */
internal class NativeCheckCore(
    private val compute: CoroutineDispatcher,
) : CheckCore {
    override suspend fun request(
        file: ByteArray,
        reversed: Boolean,
    ): String = withContext(compute) { routeCheckRequest(file.direct(), reversed) }

    override suspend fun read(
        file: ByteArray,
        reversed: Boolean,
        answer: ByteArray,
    ): RouteCheck = withContext(compute) { routeCheck(file.direct(), reversed, answer.direct()) }

    override suspend fun fixRequest(
        file: ByteArray,
        reversed: Boolean,
        problem: RouteProblem,
        options: RouteOptions,
    ): String = withContext(compute) { routeFixRequest(file.direct(), reversed, problem.fromM, problem.toM, options) }

    override suspend fun fix(
        file: ByteArray,
        reversed: Boolean,
        problem: RouteProblem,
        answer: ByteArray,
        name: String,
    ): ByteArray = withContext(compute) { routeFix(file.direct(), reversed, problem.fromM, problem.toM, answer.direct(), name) }
}

/** What a check needs from outside: the network, the library and the routing service. */
internal class CheckServices(
    val online: () -> Boolean,
    /** The file of a saved route, or null when it is gone. */
    val file: suspend (String) -> ByteArray?,
    /** Matches a line to the roads. */
    val match: suspend (String) -> RoadAnswer,
    /** Asks for a way by road. */
    val way: suspend (String) -> RoadAnswer,
)

private typealias Change = (RouteCheckState) -> RouteCheckState

/** The most stretches one tap replaces: each is a request to a service shared by everyone. */
internal const val MAX_FIXES = 10

/** How near two stretches are replaced as one: a way by road starts a little before each. */
private const val JOINED_WITHIN_M = 80.0

/**
 * The stretches to replace for [problems], in the order they are driven: those that touch or
 * nearly touch become one, so no way by road is asked for twice over the same ground.
 */
internal fun stretchesToFix(problems: List<RouteProblem>): List<RouteProblem> {
    val joined = mutableListOf<RouteProblem>()
    for (problem in problems.sortedBy { it.fromM }) {
        val last = joined.lastOrNull()
        if (last != null && problem.fromM <= last.toM + JOINED_WITHIN_M) {
            joined[joined.lastIndex] = last.copy(toM = maxOf(last.toM, problem.toM))
        } else {
            joined += problem
        }
    }
    return joined.take(MAX_FIXES)
}

/**
 * Checks the open route when the driver asks, and replaces one stretch of it when asked. One
 * request at a time, and none that the driver did not tap for. Used from the main thread.
 */
internal class RouteChecker(
    private val state: MutableStateFlow<UiState>,
    private val scope: CoroutineScope,
    private val main: CoroutineDispatcher,
    private val core: CheckCore,
    private val services: CheckServices,
    /** Opens a route file as a new route. */
    private val open: (ByteArray) -> Unit,
) {
    private var work: Job? = null

    fun check() {
        ask(CheckWork.Checking) { route, file ->
            val answer = services.match(core.request(file, route.reversed))
            val bytes = answer.bytes
            if (bytes == null) {
                failed(answer.problem, CheckFailure.NotChecked)
            } else {
                val found = core.read(file, route.reversed, bytes)
                val change: Change = { it.copy(check = found) }
                change
            }
        }
    }

    /** Leaves one problem as it is and takes it off the list and the map. */
    fun keep(problem: RouteProblem) {
        change(state.value.route) { it.copy(kept = it.kept + problem, focus = it.focus.takeIf { seen -> seen != problem }) }
    }

    fun focus(problem: RouteProblem) {
        change(state.value.route) { it.copy(focus = problem) }
    }

    /** Opens a new route called [name] with the stretch of [problem] taken by road. */
    fun fix(
        problem: RouteProblem,
        name: String,
    ) = fixEach(listOf(problem), name)

    /** Opens a new route called [name] with every stretch that has a problem taken by road. */
    fun fixAll(name: String) = fixEach(stretchesToFix(state.value.routeCheck.problems), name)

    /**
     * One request for each stretch, from the last to the first: a stretch replaced changes how
     * far along the line everything after it is, and nothing before it.
     */
    private fun fixEach(
        stretches: List<RouteProblem>,
        name: String,
    ) {
        val options = state.value.preferences.routeOptions
        if (stretches.isEmpty()) return
        ask(CheckWork.Fixing) { route, file ->
            var fixed = file
            // The first fix writes the line in the direction it is driven.
            var reversed = route.reversed
            var failure: Change? = null
            for (stretch in stretches.asReversed()) {
                // A route the driver closed or set off on is asked about no further.
                if (!route.isStill(state.value.route) || state.value.phase != Phase.Ready) return@ask { it }
                val answer = services.way(core.fixRequest(fixed, reversed, stretch, options))
                val bytes = answer.bytes
                if (bytes == null) {
                    failure = failed(answer.problem, CheckFailure.NotFixed)
                    break
                }
                fixed = core.fix(fixed, reversed, stretch, bytes, name)
                reversed = false
            }
            // Only while the driver is still looking at the route the fix is of.
            if (failure == null && route.isStill(state.value.route) && state.value.phase == Phase.Ready) open(fixed)
            failure ?: { it }
        }
    }

    private fun ask(
        doing: CheckWork,
        action: suspend (LoadedRoute, ByteArray) -> Change,
    ) {
        val route = state.value.route?.takeIf { it.canBeChecked() } ?: return
        val id = route.id ?: return
        if (state.value.routeCheck
                .of(route)
                .busy != null
        ) {
            return
        }
        // What was asked about another route is of no use any more.
        work?.cancel()
        val online = services.online()
        state.update {
            val started = it.routeCheck.of(route).copy(route = route, busy = doing.takeIf { online }, failure = null)
            it.copy(routeCheck = if (online) started else started.copy(failure = CheckFailure.Offline))
        }
        if (!online) return
        val unread = if (doing == CheckWork.Checking) CheckFailure.NotChecked else CheckFailure.NotFixed
        work =
            scope.launch(main) {
                val result =
                    try {
                        services.file(id)?.let { action(route, it) } ?: failed(null, unread)
                    } catch (_: CoreException) {
                        failed(null, unread)
                    }
                change(route) { result(it).copy(busy = null) }
            }
    }

    private fun failed(
        problem: RoadProblem?,
        otherwise: CheckFailure,
    ): Change {
        val failure =
            when (problem) {
                RoadProblem.Unreachable -> CheckFailure.Unreachable
                RoadProblem.Refused -> CheckFailure.Refused
                RoadProblem.Nothing, null -> otherwise
            }
        return { it.copy(failure = failure) }
    }

    /** Changes what is known of [route], unless another route's check has taken its place. */
    private fun change(
        route: LoadedRoute?,
        how: Change,
    ) {
        state.update { if (route != null && route.isStill(it.routeCheck.route)) it.copy(routeCheck = how(it.routeCheck)) else it }
    }
}
