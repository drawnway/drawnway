package app.drawnway

import app.drawnway.core.CoreException
import app.drawnway.core.CorrectedRoute
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RouteCheck
import app.drawnway.core.RouteCorrectionAnswer
import app.drawnway.core.RouteCorrections
import app.drawnway.core.RouteOptions
import app.drawnway.core.RouteProblem
import app.drawnway.core.correctedRoute
import app.drawnway.core.routeCheck
import app.drawnway.core.routeCheckKept
import app.drawnway.core.routeCheckRequest
import app.drawnway.core.routeCorrections
import app.drawnway.nav.RoadAnswer
import app.drawnway.nav.RoadProblem
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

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
    val problems: List<RouteProblem> get() = check?.problems?.filterNot { found -> kept.any(found::isSameAs) }.orEmpty()

    /** This, when it is about [shown], and nothing otherwise. */
    fun of(shown: LoadedRoute?): RouteCheckState = if (route != null && route.isStill(shown)) this else RouteCheckState()
}

/** The same problem of the same route, found again. What is kept of an answer has its distances in whole meters. */
private fun RouteProblem.isSameAs(other: RouteProblem): Boolean =
    kind == other.kind &&
        refused == other.refused &&
        abs(fromM - other.fromM) <= SAME_PROBLEM_M &&
        abs(toM - other.toM) <= SAME_PROBLEM_M

private const val SAME_PROBLEM_M = 1.0

/**
 * Whether a route can be held against the map: a kept one with a line that did not come from
 * the router, which already follows the roads.
 */
internal fun LoadedRoute.canBeChecked(): Boolean = !calculated && hasFile()

/** Whether a route has a line of its own, in a file of the library. */
private fun LoadedRoute.hasFile(): Boolean = toPlace == null && id != null

/** Whether both are the same loading of a route. A copy with its turns counted is no other line. */
private fun LoadedRoute?.isSameLine(other: LoadedRoute?): Boolean = this?.isStill(other) ?: (other == null)

/** A route file, and whether its line is driven from its end to its start. */
internal class DrivenFile(
    val bytes: ByteArray,
    val reversed: Boolean,
)

/** What the core does with a route file for a check. */
internal interface CheckCore {
    suspend fun request(file: DrivenFile): String

    suspend fun read(
        file: DrivenFile,
        answer: ByteArray,
        refused: List<RefusedEntry>,
    ): RouteCheck

    /** The check with what is on the device alone. Without [roads] it says that they were not checked. */
    suspend fun readKept(
        file: DrivenFile,
        roads: ByteArray?,
        refused: List<RefusedEntry>,
    ): RouteCheck

    /** The requests for a way by road around each stretch with one of [problems]. */
    suspend fun corrections(
        file: DrivenFile,
        problems: List<RouteProblem>,
        options: RouteOptions,
        refused: List<RefusedEntry>,
    ): RouteCorrections

    /** A new route file called [name], with the ways in [answers] in place of those stretches. */
    suspend fun corrected(
        file: DrivenFile,
        problems: List<RouteProblem>,
        answers: List<RouteCorrectionAnswer>,
        refused: List<RefusedEntry>,
        name: String,
    ): CorrectedRoute
}

/** The core's own functions. They need no loaded route, so they stay off the trip's thread. */
internal class NativeCheckCore(
    private val compute: CoroutineDispatcher,
) : CheckCore {
    override suspend fun request(file: DrivenFile): String = withContext(compute) { routeCheckRequest(file.bytes.direct(), file.reversed) }

    override suspend fun read(
        file: DrivenFile,
        answer: ByteArray,
        refused: List<RefusedEntry>,
    ): RouteCheck = withContext(compute) { routeCheck(file.bytes.direct(), file.reversed, answer.direct(), refused) }

    override suspend fun readKept(
        file: DrivenFile,
        roads: ByteArray?,
        refused: List<RefusedEntry>,
    ): RouteCheck = withContext(compute) { routeCheckKept(file.bytes.direct(), file.reversed, roads, refused) }

    override suspend fun corrections(
        file: DrivenFile,
        problems: List<RouteProblem>,
        options: RouteOptions,
        refused: List<RefusedEntry>,
    ): RouteCorrections = withContext(compute) { routeCorrections(file.bytes.direct(), file.reversed, problems, options, refused) }

    override suspend fun corrected(
        file: DrivenFile,
        problems: List<RouteProblem>,
        answers: List<RouteCorrectionAnswer>,
        refused: List<RefusedEntry>,
        name: String,
    ): CorrectedRoute = withContext(compute) { correctedRoute(file.bytes.direct(), file.reversed, problems, answers, refused, name) }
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
    /** The roads of the open route, once they are known. */
    val roads: StateFlow<KnownRoads?>,
)

private typealias Change = (RouteCheckState) -> RouteCheckState

/** What the open route is held against, each time one of them changes. */
private data class Held(
    val route: LoadedRoute?,
    val refused: List<RefusedEntry>,
    val roads: KnownRoads?,
)

/** What the service answered about a route, to read again when the list of refused places changes. */
private class Answered(
    val route: LoadedRoute,
    val bytes: ByteArray,
)

/**
 * Checks every route that opens with what is on the device, asks the map when the driver taps, and replaces
 * stretches when asked. It sends nothing by itself: what the map says of a route that opens comes with its
 * speed limits, which wait for the consent of the driver. One request at a time. Used from the main thread.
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
    private var answered: Answered? = null

    /** From now on holds each route that opens against the list, and against its roads once they are known. */
    fun follow(): Job =
        scope.launch(main) {
            combine(state.map { it.route to it.refused }, services.roads) { (route, refused), known ->
                val held = route?.takeIf { it.hasFile() }
                Held(held, refused, known?.takeIf { it.load == held?.load })
            }.distinctUntilChanged { before, now ->
                before.refused == now.refused && before.roads === now.roads && before.route.isSameLine(now.route)
            }.collectLatest { held -> held.route?.let { checkKept(it, held.refused, held.roads?.kept) } }
        }

    private suspend fun checkKept(
        route: LoadedRoute,
        refused: List<RefusedEntry>,
        known: ByteArray?,
    ) {
        val file = route.id?.let { services.file(it) }?.let { DrivenFile(it, route.reversed) } ?: return
        val answer = answered?.takeIf { it.route.isStill(route) }?.bytes
        val found =
            try {
                if (known == null && answer != null) {
                    core.read(file, answer, refused)
                } else {
                    core.readKept(file, known, refused)
                }
            } catch (_: CoreException) {
                // As before any check: the screen says that the route was not checked.
                return
            }
        state.update {
            if (route.isStill(it.route)) it.copy(routeCheck = it.routeCheck.of(route).copy(route = route, check = found)) else it
        }
    }

    fun check() {
        ask(CheckWork.Checking) { route, file ->
            val answer = services.match(core.request(file))
            val bytes = answer.bytes
            if (bytes == null) {
                failed(answer.problem, CheckFailure.NotChecked)
            } else {
                val found = core.read(file, bytes, state.value.refused)
                answered = Answered(route, bytes)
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
    fun fixAll(name: String) = fixEach(state.value.routeCheck.problems, name)

    /** The core says what to ask for each stretch, and joins the answers into one new route. */
    private fun fixEach(
        problems: List<RouteProblem>,
        name: String,
    ) {
        val options = state.value.preferences.routeOptions
        val refused = state.value.refused
        if (problems.isEmpty()) return
        ask(CheckWork.Fixing) { route, file ->
            val answers = mutableListOf<RouteCorrectionAnswer>()
            for (one in core.corrections(file, problems, options, refused).asked) {
                // A route the driver closed or set off on is asked about no further.
                if (!isLookedAt(route)) return@ask { it }
                val answer = services.way(one.request)
                // Answered with no way, the stretch stays as it is. Not answered, nothing is made of the rest.
                if (answer.bytes == null && answer.problem != RoadProblem.Nothing) {
                    return@ask failed(answer.problem, CheckFailure.NotFixed)
                }
                answers += RouteCorrectionAnswer(one.fromM, one.toM, answer.bytes)
            }
            val fixed = core.corrected(file, problems, answers, refused, name)
            if (fixed.replaced == 0u) return@ask failed(null, CheckFailure.NotFixed)
            // What has no way around is found again by the check of the new route.
            if (isLookedAt(route)) open(fixed.gpx)
            val change: Change = { it }
            change
        }
    }

    private fun isLookedAt(route: LoadedRoute): Boolean = route.isStill(state.value.route) && state.value.phase == Phase.Ready

    private fun ask(
        doing: CheckWork,
        action: suspend (LoadedRoute, DrivenFile) -> Change,
    ) {
        // A road route is not held against the map, but can run into what the driver has refused since.
        val route = state.value.route?.takeIf { if (doing == CheckWork.Checking) it.canBeChecked() else it.hasFile() } ?: return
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
                        services.file(id)?.let { action(route, DrivenFile(it, route.reversed)) } ?: failed(null, unread)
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
