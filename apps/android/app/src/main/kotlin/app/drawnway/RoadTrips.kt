package app.drawnway

import app.drawnway.core.AvoidedStreet
import app.drawnway.core.FoundPlace
import app.drawnway.core.Point
import app.drawnway.nav.RoadProblem
import app.drawnway.nav.RoadService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
    /** Asks again for the ways to where the open route goes, and shows them to choose among. */
    val chooseAgain: () -> Unit = {},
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
    /** Asks for the way again, out of a whole zone, given by its boundary. */
    val aroundZone: (List<Point>) -> Unit = {},
    /** Lets the route through the avoided spot at an index again. */
    val allow: (Int) -> Unit = {},
    /** Keeps an avoided spot for every route, with the street under it when the map told it. */
    val keep: (Point, String?) -> Unit = { _, _ -> },
    val forget: (Point) -> Unit = {},
    /** Looks for streets by name, near the route. */
    val findStreet: suspend (String) -> PlaceSearch = { PlaceSearch.Failed(RoadProblem.Nothing) },
    /** Asks for the way again, off the whole of a street, and through it again. */
    val avoidStreet: (FoundPlace) -> Unit = {},
    val allowStreet: (AvoidedStreet) -> Unit = {},
    /** Keeps a street avoided for every route. */
    val keepStreet: (AvoidedStreet) -> Unit = {},
    val forgetStreet: (AvoidedStreet) -> Unit = {},
    /** Lets an entry of the list through for this trip, or avoids it again. The list is not changed. */
    val lift: (UInt, Boolean) -> Unit = { _, _ -> },
    /** Shows the blocked way at an index on the map, letting nothing through. Null goes back to the route selected. */
    val look: (Int?) -> Unit = {},
    /** Lets the blocked way at an index through for this trip, and selects it. */
    val unblock: (Int) -> Unit = {},
    /** Answers whether the route may end on what the list avoids, for this trip. */
    val answerEnds: (Boolean) -> Unit = {},
    /** Changes what routes keep off, and asks for the way again with it. */
    val prefer: ((Preferences) -> Preferences) -> Unit = {},
)

/**
 * The way to a place along the roads, through the stops the driver chose. A road route is
 * kept like a route from a file, so it is followed the same way and opens again with no
 * network. Each thing the driver asks makes one request, and a few when a street is avoided.
 *
 * Used from the main thread only.
 */
internal class RoadTrips(
    private val state: MutableStateFlow<UiState>,
    private val scope: CoroutineScope,
    private val service: RoadService,
    /** Where the driver is now, asked when a route needs its start. */
    here: suspend () -> Point?,
    private val open: (RouteSource) -> Boolean,
    /** Puts a route under the trip being driven. */
    private val replace: suspend (gpx: ByteArray, rerouted: Boolean) -> Boolean,
    /** Takes a route out of the library. */
    private val drop: (String) -> Unit,
    /** The roads always avoided. */
    private val kept: KeptAvoided,
    /** Changes the choices of the driver. */
    private val choose: ((Preferences) -> Preferences) -> Unit,
    offRefused: OffRefused,
    compute: CoroutineDispatcher = Dispatchers.Default,
    /** The way the vehicle moves while it is off the route under way, so a new route leaves that way. */
    heading: suspend () -> Double? = { null },
    leaving: (String) -> String = { it },
    /** Why there is no position to leave from. */
    whyNowhere: () -> Problem = { Problem.NoPosition },
    private val habits: Habits = Habits(),
    /** What floods on some ways, while it rains hard there. */
    floods: suspend (List<FloodWay>) -> List<WayFloods>? = { null },
) {
    private val lights = LitChoices(state, scope, service)
    private val streets = Streets(service)
    private val arrivals = Arrivals(state, entranceAsker(service, compute))
    private val floodsOff = FloodsOff(state, floods)
    private val asker =
        RoadAsk(state, service, streets, here, compute, offRefused, heading, leaving, arrivals::of, whyNowhere, floodsOff = floodsOff)
    private val counts = CrossingCounts(state, scope, service, asker::again, asker::offZones, asker::driestOf)
    private val costs = AvoidCosts(state, scope, asker::through)

    /** What is still being found out about the routes shown. With one route and nothing to offer beside it, it opens after both. */
    private var counting = false
    private var costing = false
    private var asking: Job? = null

    /** What the last answer was to, asked again when the driver lets it end where they avoid. */
    private var endsFor: Asked? = null

    private val spares = SpareRoutes(state, scope, drop)

    /** Learns where a car enters each place looked at, so that a route to it does not wait. */
    suspend fun followPlaces() = arrivals.follow()

    /** The plan of the route put aside, which its file does not hold: it comes back with the route. */
    private var planAside = RoadPlan()

    /** Ends what is being planned, and brings back no route put aside for it. The plan of a trip under way is not given up. */
    val giveUp: () -> Unit = {
        if (state.value.phase != Phase.Driving) {
            counts.stop()
            lights.stop()
            costs.stop()
            if (state.value.findingRoad) asking?.cancel()
            state.update(UiState::withoutPlan)
        }
    }

    val actions =
        RoadActions(
            select = { index -> state.update { it.copy(plan = it.plan.picking(index)) } },
            go = {
                val plan = state.value.plan
                // A second tap while the first route opens is refused, and is no second choice.
                if (openChosen(plan)) choose { it.taking(plan, habits) }
            },
            cancel = {
                val given = state.value.plan
                giveUp()
                openAside(given)
            },
            chooseAgain = {
                // The route stays open until there is an answer: with none, it is still there to be driven.
                state.value.planToChooseAgain()?.let { plan ->
                    val open = state.value.route
                    planAside = state.value.plan
                    ask(plan.copy(asideId = open?.id, asideReversed = open?.reversed == true, again = true), found = ::takeInstead)
                }
            },
            findStop = {
                if (state.value.route?.id != null) planAside = state.value.plan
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
            aroundZone = { outline ->
                state.value.planNow()?.let { plan -> ask(plan.copy(zones = (plan.zones + listOf(outline)).distinct()), found = ::take) }
            },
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
            findStreet = { text -> streets.find(text, middleOfRoute()) },
            avoidStreet = { street -> state.value.planNow()?.let { ask(it, street = street, found = ::take) } },
            allowStreet = { street ->
                kept.forgetStreet(street)
                state.value.planNow()?.let { plan -> ask(plan.copy(streets = plan.streets.filterNot(street::isSameAs)), found = ::take) }
            },
            keepStreet = kept::keepStreet,
            forgetStreet = kept::forgetStreet,
            lift = { id, lifted ->
                state.update { it.copy(lifted = if (lifted) it.lifted + id else it.lifted - id) }
                // A calculated route was asked for with the list, so it is asked for again.
                val now = state.value
                if (now.route?.calculated != false) now.planNow()?.takeIf { it.destination != null }?.let { ask(it, found = ::take) }
            },
            look = { index -> state.update { it.copy(plan = it.plan.copy(looked = index)) } },
            unblock = { index ->
                counts.stop()
                lights.stop()
                costs.stop()
                state.update { now ->
                    val lifted =
                        now.lifted +
                            now.plan.blocked
                                .getOrNull(index)
                                ?.entries
                                .orEmpty()
                    now.copy(lifted = lifted, plan = now.plan.unblocked(index, lifted), problem = null)
                }
                // With the street let through there are other ways, and what they are like is not known yet.
                counts.count(state.value.plan) { shown -> if (shown.choices.size > 1) lights.ask(state.value.plan) }
            },
            answerEnds = { allowed ->
                state.update { if (allowed) it.endsAllowed() else it.endsKept() }
                if (allowed) endsFor?.let { ask(it.plan, it.best, it.street, it.found) }
            },
            prefer = { change ->
                if (!state.value.findingRoad) {
                    choose(change)
                    state.value.planNow()?.let { ask(it, found = ::take) }
                }
            },
        )

    /** Asks for the road routes from where the driver is to [place]. */
    fun routeTo(place: PlacePin) {
        arrivals.startOver()
        if (state.value.phase == Phase.Loading || state.value.phase == Phase.Driving) return
        ask(RoadPlan(destination = place), found = ::takeInstead)
    }

    /** Leaves out the next stop of the trip being driven. [left] counts the stops still ahead. */
    fun skipStop(left: Int) {
        val current = state.value
        val route = current.route ?: return
        if (!current.canSkipStop() || left < 1) return
        val plan = planUnderWay(current.plan, route) ?: return
        askUnderWay(plan.copy(stops = stopsAfterSkip(plan.stops, left), choosing = false, adding = false))
    }

    /** Goes by [stop] first on the trip being driven. [left] counts the stops still ahead. */
    fun stopAt(
        stop: PlacePin,
        left: Int,
    ) {
        val current = state.value
        val plan = current.route?.takeIf { current.canSkipStop() }?.let { planUnderWay(current.plan, it) } ?: return
        val stops = stopsAfterNew(plan.stops, stop, left) ?: return
        askUnderWay(plan.copy(stops = stops, choosing = false, adding = false))
    }

    /** Moves the end of the trip to the car park [lot], with [others] to try when it is full. */
    fun parkAt(
        lot: PlacePin,
        others: List<PlacePin>,
        left: Int,
    ) = park(left) { it.parkingAt(lot, others) }

    /** The car park is full: on to the next one. */
    fun nextLot(left: Int) = park(left) { it.nextLot() }

    private fun park(
        left: Int,
        change: (RoadPlan) -> RoadPlan?,
    ) {
        val now = state.value
        val plan = now.planNow()?.takeIf { now.canPark() }?.let(change) ?: return
        if (now.phase == Phase.Driving) {
            askUnderWay(plan.copy(stops = plan.stops.takeLast(left.coerceAtLeast(0))))
        } else {
            ask(plan, found = ::take)
        }
    }

    /** Asks for the way of a trip being driven again, and puts it under the trip. */
    private fun askUnderWay(plan: RoadPlan) {
        val known = savedIds()
        ask(plan) { found ->
            val gpx = found.chosen?.gpx
            // The route driven so far stays in the library. The one that took its place is the
            // plan's from here on, so a later change of the stops replaces that one and no other.
            val taken = gpx != null && replace(gpx, false)
            if (taken) keepAsDraft(found, known)
        }
    }

    /**
     * Calculates the route under way again from where the driver is, through the [left] stops still
     * ahead. Only for a calculated route: a line that was drawn or brought in is never replaced.
     * It is asked for by itself, so a failure is given back and not shown. With no problem, what
     * the new route still enters is given.
     */
    suspend fun reroute(
        left: Int,
        /** A route that enters a road the driver closed is not taken: the one under way stays. */
        offClosures: Boolean = false,
    ): WayBackShown {
        val before = state.value
        val route = before.route?.takeIf { it.calculated }
        val plan = route?.let { planUnderWay(before.plan, it) }
        if (plan == null || before.findingRoad || !before.canSkipStop()) return WayBackShown(problem = WayBackProblem.NoWay)
        val wanted = plan.copy(stops = plan.stops.takeLast(left.coerceAtLeast(0)), choosing = false, adding = false)
        return when (val answer = asker.routes(wanted, best = false, street = null)) {
            is PlanAnswer.Failed -> {
                val problem = if (answer.problem == Problem.RoadService) WayBackProblem.NoConnection else WayBackProblem.NoWay
                WayBackShown(problem = problem, entered = listOfNotNull(answer.blocked))
            }

            is PlanAnswer.Routes -> {
                if (!(offClosures && answer.entersClosure()) && takeRerouted(wanted, answer, before)) {
                    WayBackShown(entered = answer.entered.firstOrNull().orEmpty())
                } else {
                    WayBackShown(problem = WayBackProblem.NoWay)
                }
            }
        }
    }

    private suspend fun takeRerouted(
        wanted: RoadPlan,
        answer: PlanAnswer.Routes,
        before: UiState,
    ): Boolean {
        val gpx = answer.choices.firstOrNull()?.gpx
        val known = savedIds()
        // The driver may be asking for something else by now, which goes first.
        val asksElse = state.value.findingRoad || !state.value.stillAsking(before)
        if (gpx == null || asksElse || !replace(gpx, true)) return false
        val plan =
            wanted.copy(
                stops = answer.stops,
                streets = answer.streets,
                choices = answer.choices,
                selected = 0,
                unlit = emptyList(),
                lanes = emptyList(),
                byDriver = false,
                entered = answer.entered,
                notice = answer.notice,
                // Which way the driver picked is not known of the next one.
                floods = answer.floods,
            )
        state.update { it.noticing(answer.notice) }
        keepAsDraft(plan, known)
        return true
    }

    /** The route the trip began on stays in the library. The one now under it only took its place, and goes with the trip. */
    private val keepAsDraft: (RoadPlan, Set<String>) -> Unit = { plan, known ->
        val opened =
            state.value.route
                ?.id
                ?.takeUnless(known::contains)
        // Not the plan's to take out: [spares] does, and leaves one the driver has made theirs.
        state.update { it.copy(plan = plan.copy(draft = null)) }
        opened?.let(spares::add)
    }

    /** Where a street is looked for: along the route shown, not where the driver is. */
    private val middleOfRoute: () -> Point? = {
        val now = state.value
        now.shownLine().let { it.getOrNull(it.size / 2) } ?: now.planNow()?.destination?.point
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
        ask(plan.copy(stops = stops), best, found = ::take)
    }

    private fun backToRoute() {
        val plan = state.value.plan
        if (plan.goesBackToChoices()) {
            state.update { it.copy(plan = plan.copy(adding = false, choosing = true), place = null) }
        } else if (plan.chosen == null && plan.asideId != null) {
            // A route from the library has no answer of the service to open again: it is its file.
            state.update { it.copy(plan = RoadPlan(), place = null) }
            openAside(plan)
        } else {
            openChosen(plan)
        }
    }

    /** Opens the route [plan] put aside again, when there is one: what came after it was given up. */
    private fun openAside(plan: RoadPlan) {
        val aside = plan.asideId ?: return
        if (state.value.phase != Phase.Idle) return
        val opens = open(RouteSource.Saved(aside, plan.asideReversed))
        // Opening a route clears the plan of the one before, so this one is set after.
        state.update { if (opens) it.copy(plan = planAside) else it.copy(problem = Problem.Other) }
    }

    /** A route that could not be read leaves the screen empty: the one [plan] put aside comes back, and what went wrong is still said. */
    private val bringBackUnlessOpen: suspend (RoadPlan) -> Unit = { plan ->
        val failed = state.value
        if (failed.phase == Phase.Idle && failed.problem != null && plan.asideId != null) {
            openAside(plan)
            state.first { it.phase != Phase.Loading }
            state.update { it.copy(problem = failed.problem) }
        }
    }

    private val savedIds: () -> Set<String> = {
        state.value.saved
            .map { it.id }
            .toSet()
    }

    /** As [take], in the stead of the route open, which stayed until there was an answer. */
    private fun takeInstead(found: RoadPlan) {
        state.update { it.withoutRoute() }
        take(found)
    }

    /** Several routes to a place are shown to choose from. One is opened at once. */
    private fun take(found: RoadPlan) {
        val idle = state.value.phase == Phase.Idle
        val more =
            found.choices.size > 1 || state.value.preferences.crossesAtLights || counts.looksFurther(found) || costs.hasListedNear(found)
        if (idle && more) {
            state.update { it.copy(plan = found.copy(choosing = true, adding = false), place = null, note = null) }
            counting = true
            costing = true
            counts.count(found) { shown ->
                counting = false
                afterCounts(shown)
            }
            costs.ask(found) {
                costing = false
                openIfAlone()
            }
        } else {
            openChosen(found)
            costs.ask(found)
        }
    }

    private fun openIfAlone() {
        if (counting || costing) return
        val now = state.value.plan
        val alone = now.choices.size == 1 && now.blocked.isEmpty()
        if (alone && now.choosing && !now.adding) openChosen(now)
    }

    /** One route with nothing to choose opens by itself. The street lights are asked about last, of the routes that stay. */
    private fun afterCounts(shown: RoadPlan) {
        val now = state.value.plan
        // The driver may be looking for a place to add meanwhile.
        if (!now.choosing || now.adding) return
        if (shown.choices.size > 1) {
            state.update { it.usualFirst(habits) }
            lights.ask(state.value.plan)
        } else {
            openIfAlone()
        }
    }

    private fun openChosen(plan: RoadPlan): Boolean {
        val chosen = plan.toOpen ?: return false
        counts.stop()
        lights.stop()
        val known = savedIds()
        val ends = state.value.endsOn
        val opens = open(RouteSource.Fetched(chosen.gpx, Searched(plan.nameOf(chosen))))
        if (opens) {
            // Opening a route clears the plan of the one before, so this one is set after.
            val opened = plan.copy(choosing = false, adding = false, asideId = null, improving = false, again = false)
            val note = Note.OnlyWay.takeIf { plan.again && plan.choices.size == 1 }
            state.update { it.copy(plan = opened, note = note ?: it.note, endsOn = ends) }
            scope.launch {
                takeDraft(plan.draft, known)
                bringBackUnlessOpen(plan)
            }
        } else {
            state.update { it.copy(problem = Problem.Other) }
        }
        return opens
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
        street: FoundPlace? = null,
        found: suspend (RoadPlan) -> Unit,
    ) {
        if (state.value.findingRoad) return
        counts.stop()
        lights.stop()
        costs.stop()
        state.update { it.copy(findingRoad = true, problem = null, endsOn = emptyList()) }
        val before = state.value
        asking =
            scope.launch {
                val answer = asker.routes(wanted, best, street)
                state.update { it.copy(findingRoad = false) }
                // The driver moved on to something else meanwhile: the answer is to an old question.
                if (!state.value.stillAsking(before)) return@launch
                endsFor = Asked(wanted, best, street, found)
                state.update { it.withEnds(answer.endsOn) }
                when (answer) {
                    is PlanAnswer.Failed -> {
                        state.update { it.copy(problem = answer.problem, blocked = answer.blocked) }
                        if (answer.problem == Problem.NoRoadAround && before.phase == Phase.Idle) costs.offerOnlyThrough(wanted)
                    }

                    is PlanAnswer.Routes -> {
                        // What was counted before was of other routes.
                        val asked = wanted.copy(stops = answer.stops, streets = answer.streets, lowEmission = answer.lowEmission)
                        found(
                            asked
                                .copy(
                                    choices = answer.choices,
                                    selected = 0,
                                    unlit = emptyList(),
                                    lanes = emptyList(),
                                    usual = null,
                                    byDriver = false,
                                    improving = false,
                                    entered = answer.entered,
                                    blocked = emptyList(),
                                    looked = null,
                                    notice = answer.notice,
                                    emissionKnown = answer.emissionKnown,
                                    floods = answer.floods,
                                    drier = answer.drier,
                                    wetter = answer.wetter,
                                ),
                        )
                        answer.notice?.let { notice -> state.update { it.copy(problem = notice) } }
                    }
                }
            }
    }

    private fun UiState.stillAsking(before: UiState): Boolean =
        phase == before.phase &&
            route?.id == before.route?.id &&
            // The card of the place asked about was closed, or another one opened.
            place == before.place &&
            planNow()?.destination == before.planNow()?.destination
}

/** A question to the route service, to be asked again as it was. */
private class Asked(
    val plan: RoadPlan,
    val best: Boolean,
    val street: FoundPlace?,
    /** What is done with the answer. */
    val found: suspend (RoadPlan) -> Unit,
)

/** The state told of [notice], of the route that takes the place of the plan's, whose own notice goes with it. */
internal fun UiState.noticing(notice: Problem?): UiState = copy(problem = notice ?: problem.takeUnless { it == plan.notice })
