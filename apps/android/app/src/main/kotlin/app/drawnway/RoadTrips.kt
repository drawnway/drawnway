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
) {
    val actions =
        RoadActions(
            select = { index -> state.update { it.copy(plan = it.plan.selecting(index)) } },
            go = { openChosen(state.value.plan) },
            cancel = { state.update { it.copy(plan = RoadPlan()) } },
            findStop = {
                state.update { now -> now.withoutRoute().copy(plan = (now.planNow() ?: now.plan).copy(adding = true, choosing = false)) }
            },
            backToRoute = ::backToRoute,
            addStop = { stop -> stopsWith(stopsNow(), stop)?.let(::replan) },
            moveStop = { index, by -> movedStop(stopsNow(), index, by)?.let(::replan) },
            removeStop = { index -> withoutStop(stopsNow(), index)?.let(::replan) },
            bestOrder = { stopsNow().takeIf { it.size >= STOPS_TO_ORDER }?.let { replan(it, best = true) } },
            avoid = { spot -> reroute { withAvoided(it, spot) } },
            allow = { index -> reroute { withoutAvoided(it, index) } },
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
        if (current.phase != Phase.Driving || current.demo || left < 1) return
        val plan = planUnderWay(current.plan, route) ?: return
        ask(plan.copy(stops = stopsAfterSkip(plan.stops, left), choosing = false, adding = false)) { found ->
            val gpx = found.chosen?.gpx
            if (gpx != null && replace(gpx)) state.update { it.copy(plan = found) }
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
        if (plan.choices.size > 1 && plan.stops.isEmpty()) {
            state.update { it.copy(plan = plan.copy(adding = false, choosing = true), place = null) }
        } else {
            openChosen(plan)
        }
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
        if (open(RouteSource.Fetched(chosen.gpx))) {
            // Opening a route clears the plan of the one before, so this one is set after.
            state.update { it.copy(plan = plan.copy(choosing = false, adding = false)) }
            scope.launch { takeDraft(plan.draft) }
        } else {
            state.update { it.copy(problem = Problem.Other) }
        }
    }

    /** Once the route is open, it is the plan's, and the one the plan opened before goes. */
    private val takeDraft: suspend (String?) -> Unit = { before ->
        val opened = state.first { it.phase != Phase.Loading }.route?.id
        if (opened != null && state.value.plan.destination != null) {
            state.update { it.copy(plan = it.plan.copy(draft = opened)) }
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
        phase == before.phase && route?.id == before.route?.id && planNow()?.destination == before.planNow()?.destination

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
            roadRouteRequest(from, plan.stops.map { it.point }, to, state.value.preferences.routeOptions, plan.avoided)
        } catch (_: CoreException) {
            null
        }
}
