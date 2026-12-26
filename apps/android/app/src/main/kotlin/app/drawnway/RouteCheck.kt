package app.drawnway

import app.drawnway.core.Core
import app.drawnway.core.CoreException
import app.drawnway.core.CorrectedRoute
import app.drawnway.core.Point
import app.drawnway.core.ProblemKind
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RoadTile
import app.drawnway.core.RouteCheck
import app.drawnway.core.RouteCorrectionAnswer
import app.drawnway.core.RouteCorrections
import app.drawnway.core.RouteOptions
import app.drawnway.core.RouteProblem
import app.drawnway.core.WarnedStretch
import app.drawnway.core.correctedRoute
import app.drawnway.core.routeCheck
import app.drawnway.core.routeCheckKept
import app.drawnway.core.routeCheckRequests
import app.drawnway.core.routeCheckWithHours
import app.drawnway.core.routeCheckWithRules
import app.drawnway.core.routeCorrections
import app.drawnway.core.routeHoursTiles
import app.drawnway.core.routeRulesKept
import app.drawnway.core.routeRulesQuery
import app.drawnway.nav.RoadAnswer
import app.drawnway.nav.RoadProblem
import app.drawnway.nav.RoadService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

/** Why the last tap gave nothing. */
enum class CheckFailure { Offline, Unreachable, Refused, ServerError, NotChecked, NotFixed, InsideZone, ZoneNeedsRegion }

/** The check of the open route against the map. Kept in memory, for one route at a time. */
data class RouteCheckState(
    /** The route all of this is about. What was found on another route is never shown. */
    val route: LoadedRoute? = null,
    val busy: Boolean = false,
    val check: RouteCheck? = null,
    val failure: CheckFailure? = null,
    /** What the driver already chose to drive as drawn. */
    val asDrawn: KeptAsDrawn? = null,
    /** The problem the map was asked to show. */
    val focus: RouteProblem? = null,
    /** What is kept of the banned turns and limits of size the map told of the route. */
    val rules: String? = null,
    /** Whether the check was for a large vehicle, whose limits then matter. */
    val sized: Boolean = false,
) {
    val problems: List<RouteProblem> get() = check?.problems.orEmpty()

    /** This, when it is about [shown], and nothing otherwise. */
    fun of(shown: LoadedRoute?): RouteCheckState = if (route != null && route.isStill(shown)) this else RouteCheckState()
}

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
    suspend fun requests(file: DrivenFile): List<String>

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

    /** What to ask the map about the banned turns and limits of size. Null for a core that asks nothing. */
    suspend fun rulesQuery(
        file: DrivenFile,
        options: RouteOptions,
    ): String? = null

    /** The answer to [rulesQuery] as the text to keep. */
    suspend fun rulesKept(
        file: DrivenFile,
        answer: ByteArray,
        options: RouteOptions,
    ): String? = null

    /** [check] with what [rulesKept] wrote added to it. With [newerHours] the closed roads of it are left for [withHours]. */
    suspend fun withRules(
        file: DrivenFile,
        check: RouteCheck,
        kept: String,
        options: RouteOptions,
        at: LocalMoment,
        newerHours: Boolean = false,
    ): RouteCheck = check

    /** The files of closed roads the line runs through. */
    suspend fun hoursTiles(file: DrivenFile): List<RoadTile> = emptyList()

    /** [check] with the roads of [files] that are closed at this hour, in place of what it knew of them. */
    suspend fun withHours(
        file: DrivenFile,
        check: RouteCheck,
        files: List<ByteArray>,
        options: RouteOptions,
        at: LocalMoment,
    ): RouteCheck = check
}

/** The core's own functions. They need no loaded route, so they stay off the trip's thread. */
internal class NativeCheckCore(
    private val compute: CoroutineDispatcher,
) : CheckCore {
    override suspend fun requests(file: DrivenFile): List<String> =
        withContext(compute) { routeCheckRequests(file.bytes.direct(), file.reversed) }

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

    override suspend fun rulesQuery(
        file: DrivenFile,
        options: RouteOptions,
    ): String = withContext(compute) { routeRulesQuery(file.bytes.direct(), file.reversed, options) }

    override suspend fun rulesKept(
        file: DrivenFile,
        answer: ByteArray,
        options: RouteOptions,
    ): String = withContext(compute) { routeRulesKept(file.bytes.direct(), file.reversed, answer.direct(), options) }

    override suspend fun withRules(
        file: DrivenFile,
        check: RouteCheck,
        kept: String,
        options: RouteOptions,
        at: LocalMoment,
        newerHours: Boolean,
    ): RouteCheck =
        withContext(compute) {
            routeCheckWithRules(file.bytes.direct(), file.reversed, check, kept, options, at.unixMs, at.utcOffsetMin, newerHours)
        }

    override suspend fun hoursTiles(file: DrivenFile): List<RoadTile> =
        withContext(compute) { routeHoursTiles(file.bytes.direct(), file.reversed) }

    override suspend fun withHours(
        file: DrivenFile,
        check: RouteCheck,
        files: List<ByteArray>,
        options: RouteOptions,
        at: LocalMoment,
    ): RouteCheck =
        withContext(compute) {
            routeCheckWithHours(file.bytes.direct(), file.reversed, check, files, options, at.unixMs, at.utcOffsetMin)
        }
}

/** What a check needs from outside: the network, the library and the routing service. */
internal class CheckServices(
    val online: () -> Boolean,
    /** The file of a saved route, or null when it is gone. */
    val file: suspend (String) -> ByteArray?,
    /** Matches a line to the roads, see [matchInPieces]. */
    val match: suspend (List<String>) -> RoadAnswer,
    /** Asks for a way by road. */
    val way: suspend (String) -> RoadAnswer,
    /** The roads of the open route, once they are known. */
    val roads: StateFlow<KnownRoads?>,
    /** The corrected version of a saved route driven one way, or null when there is none. */
    val fixed: suspend (String, Boolean) -> ByteArray?,
    /** Keeps the corrected version beside its route, with the [listMark] it was made for. False when it could not. */
    val keepFixed: suspend (String, Boolean, ByteArray, String) -> Boolean,
    /** The [listMark] the kept corrected version was made for, or null when that is not known. */
    val fixedMark: suspend (String, Boolean) -> String?,
    /** The answers kept beside a saved route driven one way, or null. */
    val answers: suspend (String, Boolean) -> ByteArray?,
    val keepAnswers: suspend (String, Boolean, ByteArray) -> Boolean,
    /** Remembers which version of a saved route driven one way the driver left it on: the corrected one or not. */
    val choose: suspend (String, Boolean, Boolean) -> Unit,
    /** Asks the map service for the banned turns and limits of size. Null with no answer. */
    val mapRules: suspend (String) -> ByteArray? = { null },
    /** The files of closed roads for some tiles, asked for or only from the device. Null when they are not known. */
    val closedRoads: suspend (List<RoadTile>, Boolean) -> ClosedFiles? = { _, _ -> null },
    /** Tells the core what to say before it is reached, on the route of a load. */
    val warn: suspend (ULong, List<WarnedStretch>) -> Unit = { _, _ -> },
    /** A way that stays out of whole zones. */
    val wayOff: suspend (String, List<List<Point>>) -> RoadAnswer = { _, _ -> RoadAnswer(problem = RoadProblem.NoRegion) },
    /** The day where the phone is, as a corrected line around a street closed now is marked with it. */
    val today: () -> String = { LocalDate.now().toString() },
    /** The time, each minute. */
    val minutes: Flow<Any?> = flowOf(null),
)

internal fun checkServices(
    online: () -> Boolean,
    shelf: RouteShelf,
    service: RoadService,
    match: suspend (List<String>) -> RoadAnswer,
    roads: StateFlow<KnownRoads?>,
    compute: CoroutineDispatcher,
    closedRoads: ClosedRoads,
    warn: suspend (ULong, List<WarnedStretch>) -> Unit = { _, _ -> },
) = CheckServices(
    online,
    shelf::bytes,
    match,
    { service.route(leavingNow(it)) },
    roads,
    shelf::fixed,
    shelf::keepFixed,
    shelf::fixedMark,
    shelf::answers,
    shelf::keepAnswers,
    shelf::choose,
    mapRules = { service.beside(it).bytes },
    closedRoads = closedRoads::of,
    warn = warn,
    minutes = everyMinute(),
    wayOff = { body, zones -> service.wayOff(leavingNow(body), zones, compute) },
)

private suspend fun CheckServices.fileOf(route: LoadedRoute): DrivenFile? {
    val id = route.id ?: return null
    // A corrected version is written in the order driven.
    return if (route.corrected) {
        fixed(id, route.reversed)?.let { DrivenFile(it, false) }
    } else {
        file(id)?.let { DrivenFile(it, route.reversed) }
    }
}

/** What finds a way, kept out of [zones] when there are any. */
private fun CheckServices.wayFor(zones: List<ZoneOff>): suspend (String) -> RoadAnswer {
    val outlines = zones.map { it.outline }
    return if (outlines.isEmpty()) way else { body -> wayOff(body, outlines) }
}

private typealias Change = (RouteCheckState) -> RouteCheckState

private fun failureOf(
    problem: RoadProblem?,
    otherwise: CheckFailure,
): CheckFailure =
    when (problem) {
        RoadProblem.Unreachable -> CheckFailure.Unreachable
        RoadProblem.Refused -> CheckFailure.Refused
        RoadProblem.Nothing -> CheckFailure.ServerError
        RoadProblem.InsideZone -> CheckFailure.InsideZone
        RoadProblem.NoRegion -> CheckFailure.ZoneNeedsRegion
        RoadProblem.NoWay, RoadProblem.NoRoad, RoadProblem.TooFar, null -> otherwise
    }

private fun failed(why: CheckFailure): Change = { it.copy(failure = why) }

/** What the open route is held against, each time one of them changes. */
private data class Held(
    val route: LoadedRoute?,
    val refused: List<RefusedEntry>,
    val roads: KnownRoads?,
    /** A list changed during a trip is held against the route again once the trip is over. */
    val driving: Boolean,
    /** Another vehicle meets other limits. */
    val vehicle: PlateVehicle,
    val online: Boolean,
)

/** What the device alone says of a route, and what it was told with. */
private class Here(
    val file: DrivenFile,
    val found: RouteCheck,
    val checked: RouteCheck,
    val rules: String?,
    val options: RouteOptions,
    val hours: ClosedFiles?,
)

/** What the service answered about a route, to read again when the list of refused places changes. */
private class Answered(
    val route: LoadedRoute,
    val bytes: ByteArray,
)

/**
 * Checks every route that opens with what is on the device and asks the map when the driver taps.
 * A line is changed only after the driver says yes to it, and never during a trip. Used from the
 * main thread.
 */
internal class RouteChecker(
    private val state: MutableStateFlow<UiState>,
    private val scope: CoroutineScope,
    private val main: CoroutineDispatcher,
    private val core: CheckCore,
    private val services: CheckServices,
    /** Opens a version of a saved route. */
    private val open: (RouteSource.Saved) -> Unit,
) {
    private var work: Job? = null
    private var correcting: Job? = null
    private var answered: Answered? = null
    private var held: Held? = null

    /** What the service said of each version of [RouteVersions], to check them again with no request. */
    private var drawnRoads: ByteArray? = null
    private var correctedRoads: ByteArray? = null

    /** From now on holds each route that opens against the list, and against its roads once they are known. */
    fun follow(): Job =
        scope.launch(main) {
            launch { endLifts() }
            // A road closes and opens while the route is looked at. Nothing is asked of the network for it.
            launch {
                services.minutes.collect {
                    val route = held?.route?.takeIf { state.value.routeCheck.dependsOnHour(it) }
                    if (route != null) checkHere(route, held?.refused.orEmpty(), held?.roads?.kept, byTheClock = true)
                }
            }
            launch {
                state.map { it.warned() }.distinctUntilChanged().collect { (load, stretches) -> services.warn(load, stretches) }
            }
            combine(state, services.roads) { now, known ->
                val held = now.route?.takeIf { it.hasFile() }
                val driving = now.phase == Phase.Driving
                val roads = known?.takeIf { it.load == held?.load }
                Held(held, now.refusedNow(), roads, driving, now.preferences.plateVehicle, now.preferences.onlineLookups)
            }.distinctUntilChanged { before, now ->
                before.refused == now.refused &&
                    before.roads === now.roads &&
                    before.driving == now.driving &&
                    before.vehicle == now.vehicle &&
                    before.online == now.online &&
                    before.route.isSameLine(now.route)
            }.collectLatest { held ->
                this@RouteChecker.held = held
                val route = held.route ?: return@collectLatest
                if (dropStale(route, held.refused)) return@collectLatest
                recall(route, held.refused)
                checkKept(route, held.refused, held.roads?.kept)
            }
        }

    /** What was lifted for a trip ends with it. */
    private suspend fun endLifts() {
        var before = state.value.tripSubject()
        state
            .filter { it.phase != Phase.Loading }
            .map { it.tripSubject() }
            .distinctUntilChanged()
            .collect { now ->
                if (tripEnded(before, now)) {
                    state.update {
                        it.copy(lifted = emptySet(), endsKept = emptySet(), closed = emptyList(), zonesOff = emptyList())
                    }
                }
                before = now
            }
    }

    /** A corrected line made for another list is put back to the line as drawn. */
    private suspend fun dropStale(
        route: LoadedRoute,
        refused: List<RefusedEntry>,
    ): Boolean {
        if (!route.corrected || services.madeFor(route, refused, state.value.versions)) return false
        val now = state.value
        // A trip being taken up again drives the line the driver already said yes to.
        if (now.phase != Phase.Ready || now.resumable?.resumeKey() == route.resumeKey()) return false
        state.update { it.copy(versions = null) }
        openVersion(route, corrected = false)
        return true
    }

    /** The versions are kept in memory: after a restart they are read back from what is beside the route. */
    private suspend fun recall(
        route: LoadedRoute,
        refused: List<RefusedEntry>,
    ) {
        val id = route.id ?: return
        if (state.value.versions?.isFor(route, refused) == true) return
        val mark = services.fixedMark(id, route.reversed)
        if (mark == null || !mark.isGoodOn(services.today()) || !isListOf(mark, refused, route.line)) return
        drawnRoads = null
        correctedRoads = null
        val found = RouteVersions(id, route.reversed, refused, VersionStatus.Ready, asked = emptyList())
        state.update { if (route.isStill(it.route)) it.copy(versions = found) else it }
    }

    /** The driver's yes to a way around a zone the plate may not enter now. The line as drawn stays beside it. */
    fun aroundZone(zone: PlateZone) {
        val now = state.value
        val route = now.route?.takeIf { now.canGoAroundZones() } ?: return
        val asked = now.withZoneOff(zone).refusedNow()
        val id = route.id ?: return
        scope.launch(main) {
            val file = services.file(id)?.let { DrivenFile(it, route.reversed) } ?: return@launch
            val inside =
                try {
                    core.readKept(file, null, asked).problems.filter { it.refused.isZone() }
                } catch (_: CoreException) {
                    // The zone does not fit in a list that is full of areas.
                    val none = RouteVersions(id, route.reversed, now.refusedNow(), VersionStatus.Asking, asked = emptyList())
                    state.update { if (route.isStill(it.route)) it.copy(versions = none.failed(CheckFailure.NotFixed)) else it }
                    emptyList()
                }
            // The list and the question change at once: between the two, the corrected line would be put back.
            if (!route.isStill(state.value.route) || !state.value.canGoAroundZones()) return@launch
            val before = state.value.versionsShown()?.takeIf { route.corrected }
            // It may be the way around something else that enters the zone, and not the line as drawn.
            val again = before?.asked.orEmpty().filterNot { it.refused.isZone() } + inside
            if (again.isEmpty()) return@launch
            state.update { it.withZoneOff(zone) }
            startCorrection(route, again)
        }
    }

    private suspend fun checkKept(
        route: LoadedRoute,
        refused: List<RefusedEntry>,
        known: ByteArray?,
    ) {
        val here = checkHere(route, refused, known) ?: return
        val file = here.file
        val newer = core.newerHours(file, services, here.hours, driving = state.value.phase == Phase.Driving)
        if (newer != null) {
            val again = core.adding(file, here.found, here.rules, here.options, newer)
            // A check the driver asked for in the meantime is the newer one.
            change(route) { if (it.check == here.checked) it.copy(check = again) else it }
        }
        core.askUnbidden(route, file, services, state.value, here.checked)?.let { fresh ->
            val again = core.adding(file, here.found, fresh, here.options, newer ?: here.hours)
            change(route) { it.copy(check = again, rules = fresh) }
            services.keepRules(route, state.value, fresh)
        }
    }

    /** The check of what is on the device, put on the screen. */
    private suspend fun checkHere(
        route: LoadedRoute,
        refused: List<RefusedEntry>,
        known: ByteArray?,
        byTheClock: Boolean = false,
    ): Here? {
        val start = state.value.routeCheck
        val file = services.fileOf(route) ?: return null
        val current = state.value.versions?.takeIf { it.isFor(route, refused) }
        val ofVersion = current?.let { if (route.corrected) correctedRoads else drawnRoads }
        val answer = answered?.takeIf { it.route.isStill(route) }?.bytes ?: ofVersion
        val found = core.readKnown(file, known, answer, refused) ?: return null
        val answers = route.id?.let { services.answers(it, route.reversed) }?.let(KeptAsDrawn::decode)
        val options = state.value.preferences.routeOptions
        val before = state.value.routeCheck.of(route)
        val kept = before.rules ?: answers?.rules
        val hours = core.hoursOf(file, services, ask = false)
        val rules = kept.takeIf { route.canBeChecked() }
        val checked = core.adding(file, found, rules, options, hours)
        state.update {
            val of = it.routeCheck.of(route).copy(route = route, check = checked, asDrawn = answers, rules = kept, sized = options.isSized)
            when {
                !route.isStill(it.route) -> it

                !byTheClock -> it.copy(routeCheck = of)

                // Another check came in the meantime, and is the newer one.
                it.routeCheck != start -> it

                else -> it.copy(routeCheck = of, versions = it.versions?.atThisHour(route, checked))
            }
        }
        return Here(file, found, checked, rules, options, hours)
    }

    /** The driver's yes for [accepted] of what the question names. The rest stays as drawn. */
    fun recalculate(accepted: List<RouteProblem>) {
        val asked = state.value.question()
        val must = asked.toBeRecalculated()
        val yes = asked.filter { it in accepted || it in must }
        val route = state.value.route
        if (yes.isEmpty() || route == null) return
        val declined = asked - yes.toSet()
        remember(route, declined)
        startCorrection(route, yes)
    }

    /** The driver keeps the route as drawn: not asked again about these, for this list. Not where no car may go. */
    fun keep() {
        val asked = state.value.question().let { it - it.toBeRecalculated() }
        val route = state.value.route ?: return
        if (asked.isNotEmpty()) remember(route, asked)
    }

    /** The driver wants the question back. What is kept on disk stays until answered again. */
    fun askAgain() {
        if (state.value.phase != Phase.Ready) return
        correcting?.cancel()
        state.update { it.copy(versions = null, routeCheck = it.routeCheck.copy(asDrawn = null)) }
    }

    private fun remember(
        route: LoadedRoute,
        problems: List<RouteProblem>,
    ) {
        val id = route.id ?: return
        if (problems.isEmpty()) return
        val now = state.value
        val known = now.routeCheck.of(route)
        val kept = KeptAsDrawn.adding(known.asDrawn, answerMark(route, now.refused), problems).copy(rules = known.rules)
        change(route) { it.copy(asDrawn = kept) }
        scope.launch(main) {
            // Not written, the question only comes back the next time the route is opened.
            val _ = services.keepAnswers(id, route.reversed, kept.encode())
        }
    }

    /** Chooses the corrected version or the line as drawn. */
    fun show(corrected: Boolean) {
        val now = state.value
        val route = now.route?.takeIf { now.phase == Phase.Ready } ?: return
        // The way back to the driver's own line needs nothing but its file.
        if (corrected && now.versionsShown()?.status != VersionStatus.Ready) return
        if (route.corrected == corrected) return
        route.id?.let { id -> scope.launch(main) { services.choose(id, route.reversed, corrected) } }
        openVersion(route, corrected)
    }

    private fun openVersion(
        route: LoadedRoute,
        corrected: Boolean,
    ) {
        route.id?.let { open(RouteSource.Saved(it, route.reversed, corrected)) }
    }

    private fun startCorrection(
        route: LoadedRoute,
        accepted: List<RouteProblem>,
    ) {
        val id = route.id ?: return
        val now = state.value
        val declined =
            now.routeCheck
                .of(route)
                .problems
                .filterNot { it in accepted }
        val asking = RouteVersions(id, route.reversed, now.refusedNow(), VersionStatus.Asking, accepted, declined)
        correcting?.cancel()
        drawnRoads = answered?.takeIf { it.route.isStill(route) }?.bytes
        correctedRoads = null
        if (!services.online()) {
            state.update { it.copy(versions = asking.failed(CheckFailure.Offline)) }
            return
        }
        state.update { it.copy(versions = asking) }
        correcting =
            scope.launch(main) {
                val done =
                    try {
                        build(route, asking)
                    } catch (_: CoreException) {
                        asking.failed(CheckFailure.NotFixed)
                    }
                // Closed, set off or another list meanwhile: the answer is to an old question.
                if (!isWanted(asking)) {
                    state.update { if (it.versions == asking) it.copy(versions = null) else it }
                    return@launch
                }
                state.update { it.copy(versions = done) }
                val shown = state.value.route
                if (done.status == VersionStatus.Ready && shown != null) openVersion(shown, corrected = true)
            }
    }

    private fun isWanted(asking: RouteVersions): Boolean {
        val now = state.value
        return now.phase == Phase.Ready && asking.isFor(now.route, now.refusedNow())
    }

    /** The core says what to ask for each bad stretch, joins the answers, and the result is checked once more. */
    private suspend fun build(
        route: LoadedRoute,
        asking: RouteVersions,
    ): RouteVersions {
        val file = services.file(asking.routeId)?.let { DrivenFile(it, asking.reversed) } ?: return asking.failed(CheckFailure.NotFixed)
        val corrections =
            core.corrections(file, asking.asked, state.value.preferences.routeOptions, asking.refused)
        if (corrections.tooMany) return asking.copy(status = VersionStatus.TooMany)
        val answers =
            when (val turns = askInTurn(corrections.asked, { isWanted(asking) }, services.wayFor(state.value.zonesOff))) {
                is Turns.All -> turns.answers
                is Turns.Failed -> return asking.failed(failureOf(turns.problem, CheckFailure.NotFixed))
                Turns.Dropped -> return asking
            }
        val fixed = core.corrected(file, asking.asked, answers, asking.refused, route.name.orEmpty())
        val told = asking.copy(noWayAround = fixed.noWayAround, notAsked = fixed.notAsked)
        if (fixed.replaced == 0u) return told.copy(status = VersionStatus.NoneFound)
        val list = listMark(asking.refused, route.line)
        val mark = if (asking.asked.any { it.kind == ProblemKind.CLOSED_NOW }) list.onlyOn(services.today()) else list
        if (!services.keepFixed(asking.routeId, asking.reversed, fixed.gpx, mark)) {
            return asking.failed(CheckFailure.NotFixed)
        }
        val made = DrivenFile(fixed.gpx, false)
        val roads = services.match(core.requests(made)).bytes
        correctedRoads = roads
        val again = if (roads == null) core.readKept(made, null, asking.refused) else core.read(made, roads, asking.refused)
        val options = state.value.preferences.routeOptions
        val rules = core.askRules(made, services.mapRules, options)
        val hours = core.hoursOf(made, services, ask = true)
        return told.copy(status = VersionStatus.Ready, left = core.adding(made, again, rules, options, hours).problems)
    }

    fun check() {
        val route = state.value.route?.takeIf { it.canBeChecked() } ?: return
        if (state.value.routeCheck
                .of(route)
                .busy
        ) {
            return
        }
        // What was asked about another route is of no use any more.
        work?.cancel()
        val online = services.online()
        state.update {
            val started = it.routeCheck.of(route).copy(route = route, busy = online, failure = null)
            it.copy(routeCheck = if (online) started else started.copy(failure = CheckFailure.Offline))
        }
        if (!online) return
        work =
            scope.launch(main) {
                val result =
                    try {
                        ask(route)
                    } catch (_: CoreException) {
                        failed(CheckFailure.NotChecked)
                    }
                change(route) { result(it).copy(busy = false) }
            }
    }

    private suspend fun ask(route: LoadedRoute): Change {
        val file = services.fileOf(route) ?: return failed(CheckFailure.NotChecked)
        val answer = services.match(core.requests(file))
        val bytes = answer.bytes ?: return failed(failureOf(answer.problem, CheckFailure.NotChecked))
        answered = Answered(route, bytes)
        val options = state.value.preferences.routeOptions
        val fresh = core.askRules(file, services.mapRules, options)
        val rules =
            fresh ?: state.value.routeCheck
                .of(route)
                .rules
        val hours = core.hoursOf(file, services, ask = true)
        var refused: List<RefusedEntry>
        var checked: RouteCheck
        do {
            refused = state.value.refusedNow()
            checked = core.adding(file, core.read(file, bytes, refused), rules, options, hours)
        } while (refused != state.value.refusedNow())
        // With another route open, what the driver answered of this one is not known here any more.
        val open = route.isStill(state.value.routeCheck.route)
        if (fresh != null && !route.corrected && open) services.keepRules(route, state.value, fresh)
        return { it.copy(check = checked, rules = rules, sized = options.isSized) }
    }

    fun focus(problem: RouteProblem) {
        change(state.value.route) { it.copy(focus = problem) }
    }

    /** Changes what is known of [route], unless another route's check has taken its place. */
    private fun change(
        route: LoadedRoute?,
        how: Change,
    ) {
        state.update { if (route != null && route.isStill(it.routeCheck.route)) it.copy(routeCheck = how(it.routeCheck)) else it }
    }
}

/** Tells the core what to say before it is reached. */
internal fun stretchesWarner(
    lane: CoroutineDispatcher,
    core: () -> Core?,
    clock: () -> ULong,
): suspend (ULong, List<WarnedStretch>) -> Unit =
    { load, stretches -> withContext(lane) { core()?.setWarnedStretches(load, stretches, clock()) } }
