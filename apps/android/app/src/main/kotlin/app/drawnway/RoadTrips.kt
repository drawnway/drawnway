package app.drawnway

import app.drawnway.core.CoreException
import app.drawnway.core.Place
import app.drawnway.core.Point
import app.drawnway.core.RoadChoice
import app.drawnway.core.roadChoices
import app.drawnway.core.roadRouteRequest
import app.drawnway.core.roadStopOrder
import app.drawnway.nav.RoadProblem
import app.drawnway.nav.RoadService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What the screen can ask of a road route and its stops. One value, so it is passed down whole. */
class RoadActions(
    val select: (Int) -> Unit = {},
    /** Opens the route selected. */
    val go: () -> Unit = {},
    val cancel: () -> Unit = {},
    /** Puts the route aside to look for a place to stop at, and brings it back. */
    val findStop: () -> Unit = {},
    val backToRoute: () -> Unit = {},
    val addStop: (PlacePin) -> Unit = {},
    /** Moves the stop at an index by so many places. */
    val moveStop: (Int, Int) -> Unit = { _, _ -> },
    val removeStop: (Int) -> Unit = {},
    /** Asks the route service for the order of the stops that makes the shortest trip. */
    val bestOrder: () -> Unit = {},
    /** Asks for the way again, off the road at this spot. */
    val avoid: (Point) -> Unit = {},
    /** Lets the route through the avoided spot at an index again. */
    val allow: (Int) -> Unit = {},
    /** Keeps an avoided spot for every route, with the street under it when the map told it. */
    val keep: (Point, String?) -> Unit = { _, _ -> },
    val forget: (Point) -> Unit = {},
)

/** What the route service came back with. */
private sealed interface Answer {
    class Routes(
        val choices: List<RoadChoice>,
        /** In the order the routes go through them. */
        val stops: List<PlacePin>,
    ) : Answer

    class Failed(
        val problem: Problem,
    ) : Answer
}

/**
 * The way to a place along the roads, through the stops the driver chose. A road route is
 * kept like a route from a file, so it is followed the same way and opens again with no
 * network. Each thing the driver asks makes at most one request.
 *
 * Used from the main thread only.
 */
internal class RoadTrips(
    private val state: MutableStateFlow<UiState>,
    private val scope: CoroutineScope,
    private val service: RoadService,
    /** Where the driver is now, asked when a route needs its start. */
    private val here: suspend () -> Point?,
    private val open: (RouteSource) -> Boolean,
    /** Puts a route under the trip being driven. */
    private val replace: suspend (ByteArray) -> Boolean,
    /** Takes a route out of the library. */
    private val drop: (String) -> Unit,
    /** The roads always avoided. */
    private val kept: KeptAvoided,
) {
    val actions =
        RoadActions(
            select = { index -> state.update { it.copy(plan = it.plan.selecting(index)) } },
            go = { openChosen(state.value.plan) },
            cancel = { state.update { it.copy(plan = RoadPlan()) } },
            findStop = {
                state.update { now ->
                    val plan = (now.planNow() ?: now.plan).copy(adding = true, choosing = false)
                    val aside = now.route?.takeIf { it.id != null }
                    val put = if (aside == null) plan else plan.copy(asideId = aside.id, asideReversed = aside.reversed)
                    now.withoutRoute().copy(plan = put)
                }
            },
            backToRoute = ::backToRoute,
            addStop = { stop -> stopsWith(stopsNow(), stop)?.let(::replan) },
            moveStop = { index, by -> movedStop(stopsNow(), index, by)?.let(::replan) },
            removeStop = { index -> withoutStop(stopsNow(), index)?.let(::replan) },
            bestOrder = { stopsNow().takeIf { it.size >= STOPS_TO_ORDER }?.let { replan(it, best = true) } },
            avoid = { spot -> reroute { withAvoided(it, spot) } },
            allow = { index ->
                // Let through here is let through for good: kept, the next answer would avoid it still.
                state.value
                    .planNow()
                    ?.avoided
                    ?.getOrNull(index)
                    ?.let(kept::forget)
                reroute { withoutAvoided(it, index) }
            },
            keep = kept::keep,
            forget = kept::forget,
        )

    /** Asks for the road routes from where the driver is to [place]. */
    fun routeTo(place: PlacePin) {
        if (state.value.phase != Phase.Idle) return
        ask(RoadPlan(destination = place), found = ::take)
    }

    /** Leaves out the next stop of the trip being driven. [left] counts the stops still ahead. */
    fun skipStop(left: Int) {
        val current = state.value
        val route = current.route ?: return
        if (!current.canSkipStop() || left < 1) return
        val plan = planUnderWay(current.plan, route) ?: return
        val known = savedIds()
        ask(plan.copy(stops = stopsAfterSkip(plan.stops, left), choosing = false, adding = false)) { found ->
            val gpx = found.chosen?.gpx
            // The route driven so far stays in the library. The one that took its place is the
            // plan's from here on, so a later change of the stops replaces that one and no other.
            if (gpx != null && replace(gpx)) state.update { it.copy(plan = found.copy(draft = it.route?.id?.takeUnless(known::contains))) }
        }
    }

    private val stopsNow: () -> List<PlacePin> = {
        state.value
            .planNow()
            ?.stops
            .orEmpty()
    }

    /** Plans again with the avoided spots changed, unless [change] has nothing to change. */
    private val reroute: ((List<Point>) -> List<Point>?) -> Unit = { change ->
        val plan = state.value.planNow()
        val avoided = plan?.let { change(it.avoided) }
        if (plan != null && avoided != null) ask(plan.copy(avoided = avoided), found = ::take)
    }

    private fun replan(
        stops: List<PlacePin>,
        best: Boolean = false,
    ) {
        val plan = state.value.planNow() ?: return
        ask(plan.copy(stops = stops), best, ::take)
    }

    private fun backToRoute() {
        val plan = state.value.plan
        val aside = plan.asideId
        if (plan.choices.size > 1 && plan.stops.isEmpty()) {
            state.update { it.copy(plan = plan.copy(adding = false, choosing = true), place = null) }
        } else if (plan.chosen == null && aside != null) {
            // A route from the library has no answer of the service to open again: it is its file.
            state.update { it.copy(plan = RoadPlan(), place = null) }
            if (!open(RouteSource.Saved(aside, plan.asideReversed))) state.update { it.copy(problem = Problem.Other) }
        } else {
            openChosen(plan)
        }
    }

    private val savedIds: () -> Set<String> = {
        state.value.saved
            .map { it.id }
            .toSet()
    }

    /** Several routes to a place are shown to choose from. One is opened at once. */
    private fun take(found: RoadPlan) {
        if (found.choices.size > 1 && state.value.phase == Phase.Idle) {
            state.update { it.copy(plan = found.copy(choosing = true, adding = false), place = null) }
        } else {
            openChosen(found)
        }
    }

    private fun openChosen(plan: RoadPlan) {
        val chosen = plan.chosen ?: return
        val known = savedIds()
        if (open(RouteSource.Fetched(chosen.gpx))) {
            // Opening a route clears the plan of the one before, so this one is set after.
            state.update { it.copy(plan = plan.copy(choosing = false, adding = false, asideId = null)) }
            scope.launch { takeDraft(plan.draft, known) }
        } else {
            state.update { it.copy(problem = Problem.Other) }
        }
    }

    /**
     * Once the route is open, it is the plan's, and the one the plan opened before goes. A route
     * that was in the library before the plan opened it is the driver's and is never the plan's
     * to take out: the service can answer with the very file of a route they saved and named.
     */
    private val takeDraft: suspend (String?, Set<String>) -> Unit = { before, known ->
        val opened = state.first { it.phase != Phase.Loading }.route?.id
        if (opened != null && state.value.plan.destination != null) {
            state.update { it.copy(plan = it.plan.copy(draft = opened.takeUnless(known::contains))) }
            if (before != null && before != opened) drop(before)
        }
    }

    private fun ask(
        wanted: RoadPlan,
        best: Boolean = false,
        found: suspend (RoadPlan) -> Unit,
    ) {
        if (state.value.findingRoad) return
        state.update { it.copy(findingRoad = true, problem = null) }
        val before = state.value
        scope.launch {
            val answer = fetch(wanted, best)
            state.update { it.copy(findingRoad = false) }
            // The driver moved on to something else meanwhile: the answer is to an old question.
            if (!state.value.stillAsking(before)) return@launch
            when (answer) {
                is Answer.Failed -> state.update { it.copy(problem = answer.problem) }
                is Answer.Routes -> found(wanted.copy(stops = answer.stops, choices = answer.choices, selected = 0))
            }
        }
    }

    private fun UiState.stillAsking(before: UiState): Boolean =
        phase == before.phase &&
            route?.id == before.route?.id &&
            // The card of the place asked about was closed, or another one opened.
            place == before.place &&
            planNow()?.destination == before.planNow()?.destination

    private suspend fun fetch(
        plan: RoadPlan,
        best: Boolean,
    ): Answer {
        val destination = plan.destination ?: return Answer.Failed(Problem.NoRoad)
        val from = here() ?: return Answer.Failed(Problem.NoLocation)
        val request = requestFor(from, plan, destination.point) ?: return Answer.Failed(Problem.NoRoad)
        val answer = service.route(request, bestOrder = best)
        val bytes = answer.bytes
        return if (bytes == null) {
            Answer.Failed(if (answer.problem == RoadProblem.Nothing) Problem.NoRoad else Problem.RoadService)
        } else {
            read(bytes, destination, if (best) ordered(bytes, plan.stops) else plan.stops)
        }
    }

    private fun read(
        bytes: ByteArray,
        destination: PlacePin,
        stops: List<PlacePin>?,
    ): Answer =
        try {
            val name = destination.name ?: placeText(destination.point)
            if (stops == null) {
                Answer.Failed(Problem.RoadService)
            } else {
                Answer.Routes(roadChoices(bytes.direct(), name, stops.map { Place(it.name, it.point) }), stops)
            }
        } catch (_: CoreException) {
            Answer.Failed(Problem.NoRoad)
        }

    /** The stops as the answer orders them. Null when it gives no order of them. */
    private val ordered: (ByteArray, List<PlacePin>) -> List<PlacePin>? = { bytes, stops ->
        inOrder(stops, roadStopOrder(bytes.direct(), stops.size.toUInt()).map { it.toInt() })
    }

    /** What to ask the route service, with the driver's choices. Null for a point off the Earth. */
    private fun requestFor(
        from: Point,
        plan: RoadPlan,
        to: Point,
    ): String? =
        try {
            val stops = plan.stops.map { it.point }
            val avoided = spotsToAvoid(plan.avoided, state.value.keptAvoided.map { it.point }, listOf(from) + stops + to)
            roadRouteRequest(from, stops, to, state.value.preferences.routeOptions, avoided)
        } catch (_: CoreException) {
            null
        }
}
