package app.drawnway

import app.drawnway.core.AvoidedStreet
import app.drawnway.core.CoreException
import app.drawnway.core.FloodPlace
import app.drawnway.core.FoundPlace
import app.drawnway.core.Place
import app.drawnway.core.Point
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RoadChoice
import app.drawnway.core.offFloods
import app.drawnway.core.requestReachingFurther
import app.drawnway.core.roadChoices
import app.drawnway.core.roadRouteRequest
import app.drawnway.core.roadStopOrder
import app.drawnway.nav.RoadAnswer
import app.drawnway.nav.RoadProblem
import app.drawnway.nav.RoadService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/** The most requests one question makes while the routes still run along a street to avoid. */
private const val MAX_ROUNDS = 3

/** What the route service came back with. */
internal sealed interface PlanAnswer {
    /** What the driver avoids and yet is going to: the destination or a stop is on it. */
    val endsOn: List<Entered>

    class Routes(
        val choices: List<RoadChoice>,
        /** In the order the routes go through them. */
        val stops: List<PlacePin>,
        /** The streets of the plan, with what was learned of them. */
        val streets: List<AvoidedStreet>,
        /** For each of [choices], the refused places it still enters. */
        val entered: List<List<Entered>> = emptyList(),
        override val endsOn: List<Entered> = emptyList(),
        /** The low emission zones the routes were asked to go around, by their boundaries. */
        val lowEmission: List<List<Point>> = emptyList(),
        /** What the driver chose to avoid and these routes do not, or may not. */
        val notice: Problem? = null,
        /** Whether the low emission zones on these routes were looked for. */
        val emissionKnown: Boolean = false,
        /** The places that flood met on the ways looked at, while it rains hard there. */
        val floods: List<FloodPlace> = emptyList(),
        /** The one of [choices] put first because others flood more. */
        val drier: RoadChoice? = null,
        /** Those of [choices] that flood more than the driest. */
        val wetter: List<RoadChoice> = emptyList(),
    ) : PlanAnswer {
        fun with(
            choices: List<RoadChoice> = this.choices,
            entered: List<List<Entered>> = this.entered,
            endsOn: List<Entered> = this.endsOn,
            lowEmission: List<List<Point>> = this.lowEmission,
            notice: Problem? = this.notice,
            emissionKnown: Boolean = this.emissionKnown,
            floods: List<FloodPlace> = this.floods,
            drier: RoadChoice? = this.drier,
            wetter: List<RoadChoice> = this.wetter,
        ) = Routes(choices, stops, streets, entered, endsOn, lowEmission, notice, emissionKnown, floods, drier, wetter)
    }

    class Failed(
        val problem: Problem,
        /** The refused place that leaves no way, when it is known. */
        val blocked: Entered? = null,
        override val endsOn: List<Entered> = emptyList(),
    ) : PlanAnswer
}

/** What came of asking for the way of a plan again. */
internal class OtherWays(
    /** The ones that can be offered. */
    val choices: List<RoadChoice>,
    /** For each of [choices], the refused places it still enters. */
    val entered: List<List<Entered>>,
    /** The route files of all of them, those along a street to avoid too. */
    val met: List<ByteArray>,
)

/** Where a request goes, asked with other streets each round. */
private class Way(
    val from: Point,
    val heading: Double?,
    val destination: PlacePin,
    val plan: RoadPlan,
    /** Where the car goes for each stop and for the destination: the way in, which may be apart from the place. */
    val ends: List<Point>,
    val best: Boolean,
    /** Whole zones kept off, by their boundaries. */
    val zones: List<List<Point>> = plan.zones,
    /** Places that flood, kept off as far as the service takes them. */
    val floods: List<FloodPlace> = emptyList(),
) {
    val points = listOf(from) + ends
    val stops = ends.dropLast(1)
    val end = ends.last()

    fun with(
        best: Boolean = this.best,
        zones: List<List<Point>> = this.zones,
        floods: List<FloodPlace> = this.floods,
    ) = Way(from, heading, destination, plan, ends, best, zones, floods)
}

/**
 * Asks the route service for a plan. A street is avoided by its stretches, and the search may
 * not know them all: when the routes still run along it, they are asked for again without the
 * stretch they took, a few times at most.
 */
internal class RoadAsk(
    private val state: StateFlow<UiState>,
    private val service: RoadService,
    private val streets: Streets,
    /** Where the driver is now. */
    private val here: suspend () -> Point?,
    /** Where requests are written and answers read: up to megabytes, not for the main thread. */
    private val compute: CoroutineDispatcher,
    private val offRefused: OffRefused,
    /** The way the vehicle moves while it is off the route under way, in degrees. */
    private val heading: suspend () -> Double? = { null },
    /** Puts the hour in a request, for the streets that close at some. */
    private val leaving: (String) -> String = { it },
    /** Where a car enters the places of a plan. */
    private val ends: suspend (RoadPlan) -> List<Point> = { plan -> (plan.stops + listOfNotNull(plan.destination)).map { it.point } },
    /** Why there is no position to start from. */
    private val whyNowhere: () -> Problem = { Problem.NoPosition },
    private val lowEmission: LowEmissionOff = LowEmissionOff(state, service, compute),
    private val floodsOff: FloodsOff = FloodsOff(state) { null },
) {
    /** [street] is one just picked, to avoid with those of the plan. */
    suspend fun routes(
        plan: RoadPlan,
        best: Boolean,
        street: FoundPlace?,
    ): PlanAnswer {
        val destination = plan.destination ?: return PlanAnswer.Failed(Problem.NoRoad)
        val from = here() ?: return PlanAnswer.Failed(whyNowhere())
        val own = street?.let { withStreet(plan.streets, streets.whole(it)) } ?: plan.streets
        // On the road the zones found before the trip are kept off, and no others are looked for.
        val driving = state.value.phase == Phase.Driving
        val zones = if (driving) plan.zones + emissionZonesOf(plan) else plan.zones
        // The same goes for the places that flood.
        val floods = if (driving && state.value.preferences.avoidFloods) plan.floodsToKeepOff() else emptyList()
        val way = Way(from, heading(), destination, plan, ends(plan), best, zones, floods)
        val away = own + streetsNear(state.value.refusedNow().wholeStreets(), own, way.points)
        val kept = if (floods.isEmpty()) null else routesOf(way, away, own.size, explain = false) as? PlanAnswer.Routes
        // A way through a place that floods is better than none.
        val answer = dryOrClear(kept) { routesOf(way.with(floods = emptyList()), away, own.size) }
        val ends = endsOn(way, answer)
        if (answer is PlanAnswer.Failed) return PlanAnswer.Failed(answer.problem, answer.blocked, ends)
        val routes = offFloods(outOfEmissionZones(answer as PlanAnswer.Routes, way, away, own.size), way, away, own.size)
        val entered = withContext(compute) { routes.choices.map(offRefused::entered) }
        // Nothing is looked for on the road, and what was met before the trip still floods.
        return routes.with(entered = entered, endsOn = ends, floods = if (driving) plan.floodsToKeepOff() else routes.floods)
    }

    private suspend fun routesOf(
        way: Way,
        away: List<AvoidedStreet>,
        own: Int,
        explain: Boolean = true,
    ): PlanAnswer {
        val write: suspend (List<AvoidedStreet>) -> String? = { streets -> withContext(compute) { requestFor(way, streets) } }
        var explains = explain
        return offStreets(away, own, write) { request, streets ->
            // With a route in hand a failure is dropped, so its cause is not worth asking for,
            // unless only the wider request found that route.
            once(way, request, streets, explains).also { explains = it.endsNearby() }
        }
    }

    private suspend fun outOfEmissionZones(
        routes: PlanAnswer.Routes,
        way: Way,
        away: List<AvoidedStreet>,
        own: Int,
    ): PlanAnswer.Routes {
        if (!lowEmission.wanted) {
            val avoids = state.value.preferences.avoidLowEmission
            val known = avoids && way.plan.emissionKnown
            val notice = Problem.LowEmissionUnknown.takeIf { avoids && !known }
            return routes.with(lowEmission = way.plan.lowEmission, notice = routes.notice ?: notice, emissionKnown = known)
        }
        val apart: suspend (List<List<Point>>) -> List<List<Point>> = { outlines ->
            withContext(compute) { requestFor(way, away) }?.let { zonesOutside(it, outlines, compute) }.orEmpty()
        }
        val off =
            offEmissionZones(routes, { lowEmission.entered(it, way.points) }, apart) { outlines ->
                routesOf(
                    way.with(zones = way.zones + outlines),
                    away,
                    own,
                    routes.endsNearby(),
                )
            }
        // Where the route ends matters more to the driver than the zone it goes through.
        return off.with(notice = routes.notice ?: off.notice, emissionKnown = off.notice != Problem.LowEmissionUnknown)
    }

    /** While it rains hard on the first of the routes, the one that floods least goes first, also when it has to be asked for. */
    private suspend fun offFloods(
        routes: PlanAnswer.Routes,
        way: Way,
        away: List<AvoidedStreet>,
        own: Int,
    ): PlanAnswer.Routes =
        driestFirst(routes, floodsOff::on) { places ->
            // Asked for the best order of stops again, the answer could be of another trip.
            if (way.best && way.stops.isNotEmpty()) return@driestFirst null
            val zones = if (state.value.preferences.avoidLowEmission) routes.lowEmission else emptyList()
            val other = routesOf(way.with(zones = way.zones + zones, floods = places), away, own, routes.endsNearby())
            (other as? PlanAnswer.Routes)?.let { found ->
                val open = found.choices.filter { routes.isAlongAvoided() || it.stillAlong.isEmpty() }
                // It may go beyond the part of the map asked about for the first routes.
                found.with(choices = lowEmission.stillClearOf(open))
            }
        }

    /** Of ways found with [again] or offered already, the one to offer first where places on them flood. */
    suspend fun driestOf(
        choices: List<RoadChoice>,
        base: RoadChoice?,
    ): Driest? = floodsOff.driestOf(choices, base)

    private fun emissionZonesOf(plan: RoadPlan): List<List<Point>> =
        if (state.value.preferences.avoidLowEmission) plan.lowEmission else emptyList()

    /** The way of [plan] once more, its request [written] anew. Null when there is none, or nothing new to ask. */
    suspend fun again(
        plan: RoadPlan,
        written: (String) -> String?,
    ): OtherWays? {
        val destination = plan.destination
        val from =
            plan.chosen
                ?.line
                ?.firstOrNull()
        if (destination == null || from == null) return null
        val way = Way(from, heading(), destination, plan, ends(plan), best = false, plan.zones + emissionZonesOf(plan))
        val away = plan.streets + streetsNear(state.value.refusedNow().wholeStreets(), plan.streets, way.points)
        val request = withContext(compute) { requestFor(way, away)?.let(written) } ?: return null
        val answer = once(way, request, away, explain = false) as? PlanAnswer.Routes ?: return null
        // Another way along a street to avoid would be no better.
        val clear = lowEmission.clearOf(answer.choices.filter { it.stillAlong.isEmpty() })
        val entered = withContext(compute) { clear.map(offRefused::entered) }
        return OtherWays(clear, entered, met = answer.choices.map { it.gpx })
    }

    /** Those of the ways found with [again] that enter no low emission zone, when those are kept off. */
    suspend fun offZones(choices: List<RoadChoice>): List<RoadChoice> = lowEmission.stillClearOf(choices)

    /** Nobody is asked while driving, so it is not looked for then. */
    private suspend fun endsOn(
        way: Way,
        answer: PlanAnswer,
    ): List<Entered> {
        val now = state.value
        val refused = now.refusedNow().filter { entry -> entry.id in now.refused.map { it.id } }
        if (refused.isEmpty() || now.phase == Phase.Driving) return emptyList()
        val places = way.points.drop(1)
        val choices = (answer as? PlanAnswer.Routes)?.choices.orEmpty()
        val found =
            withContext(compute) {
                val here = offRefused.at(places).filterNot(Entered::isClosure)
                here + refused.streetsAtEnds(choices.flatMap { it.stillAlong }, places)
            }
        // Kept off the street of the destination, a route ends on the next one and does not name it.
        val known = found.map { it.refused }.toSet()
        val hidden = refused.filter { it.id !in known }.thatHold(places)
        val through = if (hidden.isEmpty()) emptyList() else throughAll(way, hidden)
        return (found + hidden.streetsAtEnds(through.flatMap { it.stillAlong }, places)).distinctBy { it.refused }
    }

    /** The routes there would be with nothing of the list kept off, to tell what of it is at their ends. */
    private suspend fun throughAll(
        way: Way,
        refused: List<RefusedEntry>,
    ): List<RoadChoice> {
        val streets = streetsNear(refused.wholeStreets(), emptyList(), way.points)
        if (streets.isEmpty()) return emptyList()
        return freely(way.with(zones = emptyList()), emptyList(), streets)
    }

    /** The ways of [plan] with nothing of the list kept off, and what of it each goes through. The streets of the plan still are. */
    suspend fun through(plan: RoadPlan): List<BlockedWay> {
        val from =
            plan.chosen
                ?.line
                ?.firstOrNull() ?: here()
        val destination = plan.destination
        if (from == null || destination == null) return emptyList()
        val way = Way(from, heading(), destination, plan, ends(plan), best = false, plan.zones + emissionZonesOf(plan))
        val refused = state.value.refusedNow()
        val near = streetsNear(refused.wholeStreets(), plan.streets, way.points)
        val found = freely(way, plan.streets, plan.streets + near)
        return withContext(compute) {
            found.map {
                val entered = (offRefused.entered(it) + refused.along(it, near)).distinctBy(Entered::refused)
                BlockedWay(it, entered, offRefused.stretches(it) + it.partsOn(near))
            }
        }
    }

    private suspend fun freely(
        way: Way,
        off: List<AvoidedStreet>,
        /** Told of, where a route runs along one. */
        named: List<AvoidedStreet>,
    ): List<RoadChoice> {
        val options = state.value.preferences.routeOptions
        val request =
            try {
                roadRouteRequest(way.from, way.heading, way.stops, way.end, options, way.plan.avoided, off)
            } catch (_: CoreException) {
                return emptyList()
            }
        val inOrder = way.with(best = false)
        val bytes = asked(inOrder, request).bytes ?: return emptyList()
        return withContext(compute) { (read(bytes, null, inOrder, named) as? PlanAnswer.Routes)?.choices.orEmpty() }
    }

    private suspend fun once(
        way: Way,
        request: String?,
        away: List<AvoidedStreet>,
        /** Whether to find out why there is no way, which asks again. */
        explain: Boolean = true,
        /** Whether nothing the driver avoids is to be kept off. */
        bare: Boolean = false,
    ): PlanAnswer {
        val answer = request?.let { body -> if (bare) asked(way, body) else offRefused.route(body) { asked(way, it) } }
        val bytes = answer?.bytes
        return when {
            bytes != null -> withContext(compute) { read(bytes, answer.order, way, away) }
            answer == null || answer.problem == RoadProblem.NoRoad -> PlanAnswer.Failed(Problem.NoRoad)
            answer.problem == RoadProblem.TooFar -> PlanAnswer.Failed(Problem.TooFar)
            answer.problem == RoadProblem.NoWay -> if (explain) noWay(way, request, away) else PlanAnswer.Failed(Problem.NoRoad)
            answer.problem == RoadProblem.InsideZone -> PlanAnswer.Failed(Problem.InsideZone)
            answer.problem == RoadProblem.NoRegion -> PlanAnswer.Failed(Problem.ZoneNeedsRegion)
            else -> PlanAnswer.Failed(Problem.RoadService)
        }
    }

    /** A driver already inside a zone is led on all the same: the way out of it is a way through it. The other zones are still kept off. */
    private suspend fun asked(
        way: Way,
        timeless: String,
    ): RoadAnswer {
        val request = leaving(timeless)
        val zones = way.zones
        if (zones.isEmpty()) return service.route(request, bestOrder = way.best)
        val answer = service.wayOff(request, zones, compute, way.best)
        val leaving = answer.problem == RoadProblem.InsideZone && state.value.phase == Phase.Driving
        if (!leaving) return answer
        val others = zonesOutside(request, zones, compute)
        return if (others.isEmpty()) service.route(request, bestOrder = way.best) else service.wayOff(request, others, compute, way.best)
    }

    private suspend fun noWay(
        way: Way,
        request: String,
        away: List<AvoidedStreet>,
    ): PlanAnswer {
        val now = state.value
        val avoidsRoads = away.isNotEmpty() || spots(way).isNotEmpty() || now.refusedNow().isNotEmpty()
        val avoids = avoidsRoads || way.zones.isNotEmpty() || now.preferences.avoidUnpaved
        val bare = way.with(best = false, zones = emptyList())
        return whyNoWay(
            withoutAvoiding = if (avoids) ({ once(bare, bareRequest(bare), emptyList(), explain = false, bare = true) }) else null,
            further = {
                val wide = withContext(compute) { requestReachingFurther(request, moving = now.phase == Phase.Driving) }
                once(way, wide, away, explain = false)
            },
            blocked = { withContext(compute) { offRefused.at(way.points) }.firstOrNull() },
        )
    }

    /** The request of [way] with nothing the driver avoids left out. */
    private suspend fun bareRequest(way: Way): String =
        withContext(compute) {
            val options =
                state.value.preferences.routeOptions
                    .copy(avoidUnpaved = false)
            roadRouteRequest(way.from, way.heading, way.stops, way.end, options, emptyList(), emptyList())
        }

    private fun read(
        bytes: ByteArray,
        order: List<Int>?,
        way: Way,
        away: List<AvoidedStreet>,
    ): PlanAnswer =
        try {
            val options = state.value.preferences.routeOptions
            val name = way.plan.nameTo(way.destination)
            val stops = if (way.best) inOrder(way.plan.stops, order ?: orderIn(bytes, way.plan.stops.size)) else way.plan.stops
            if (stops == null) {
                PlanAnswer.Failed(Problem.RoadService)
            } else {
                val places = stops.map { Place(it.name, it.point) }
                val parts = state.value.refusedNow().partsOfStreets()
                PlanAnswer.Routes(roadChoices(bytes.direct(), name, places, away, options, parts), stops, away)
            }
        } catch (_: CoreException) {
            PlanAnswer.Failed(Problem.NoRoad)
        }

    private fun orderIn(
        bytes: ByteArray,
        stops: Int,
    ): List<Int> = roadStopOrder(bytes.direct(), stops.toUInt()).map { it.toInt() }

    private fun spots(way: Way): List<Point> = state.value.spotsOff(way.plan.avoided, way.points)

    /** What to ask the route service, with the driver's choices. Null for a point off the Earth. */
    private fun requestFor(
        way: Way,
        away: List<AvoidedStreet>,
    ): String? =
        try {
            val options = state.value.preferences.routeOptions
            val request = offRefused.off(roadRouteRequest(way.from, way.heading, way.stops, way.end, options, spots(way), away))
            if (way.floods.isEmpty()) request else offFloods(request, way.floods) ?: request
        } catch (_: CoreException) {
            null
        }
}

/** Whether these are given though all of them run along a street to avoid. */
private fun PlanAnswer.Routes.isAlongAvoided() = choices.all { it.stillAlong.isNotEmpty() }

/** Whether it goes to the open road near a place, the one at it being closed. */
private fun PlanAnswer.endsNearby() = this is PlanAnswer.Routes && notice == Problem.NearestOpenRoad

/**
 * What to make of there being no way. What the driver avoids is to blame only when there is one
 * [withoutAvoiding] it, which is null when nothing is avoided. Otherwise the nearest road at an
 * end lets no car through, as a street closed at this hour does, and [further] looks for a way to
 * the roads around it.
 */
internal suspend fun whyNoWay(
    withoutAvoiding: (suspend () -> PlanAnswer)?,
    further: suspend () -> PlanAnswer,
    blocked: suspend () -> Entered?,
): PlanAnswer {
    val bare = withoutAvoiding?.invoke()
    return when {
        bare is PlanAnswer.Routes -> PlanAnswer.Failed(Problem.NoRoadAround, blocked())

        // Nothing was learned, so nothing is blamed.
        bare is PlanAnswer.Failed && bare.problem != Problem.NoRoad -> bare

        else -> further().let { if (it is PlanAnswer.Routes) it.with(notice = Problem.NearestOpenRoad) else it }
    }
}

/**
 * Routes that stay off the streets [away], asking at most [rounds] times. The first [own] of the
 * streets are the plan's. When no route is clear of them, the ones that still run along one are
 * given as they are, for the driver to be told.
 */
internal suspend fun offStreets(
    away: List<AvoidedStreet>,
    own: Int,
    request: suspend (List<AvoidedStreet>) -> String?,
    rounds: Int = MAX_ROUNDS,
    ask: suspend (String?, List<AvoidedStreet>) -> PlanAnswer,
): PlanAnswer {
    val asked = request(away)
    val answer = ask(asked, away)
    if (answer !is PlanAnswer.Routes) return answer
    val clear = answer.choices.filter { it.stillAlong.isEmpty() }
    val known = if (clear.isEmpty()) missing(away, answer.choices.flatMap { it.stillAlong }) else away
    // The same request again would bring the same answer.
    val again = if (rounds > 1 && request(known) != asked) offStreets(known, own, request, rounds - 1, ask) else null
    return again as? PlanAnswer.Routes
        ?: PlanAnswer.Routes(clear.ifEmpty { answer.choices }, answer.stops, away.take(own), notice = answer.notice)
}
