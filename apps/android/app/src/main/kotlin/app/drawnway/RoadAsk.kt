package app.drawnway

import app.drawnway.core.AvoidedStreet
import app.drawnway.core.CoreException
import app.drawnway.core.FoundPlace
import app.drawnway.core.Place
import app.drawnway.core.Point
import app.drawnway.core.RoadChoice
import app.drawnway.core.roadChoices
import app.drawnway.core.roadRouteRequest
import app.drawnway.core.roadStopOrder
import app.drawnway.nav.RoadProblem
import app.drawnway.nav.RoadService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/** The most requests one question makes while the routes still run along a street to avoid. */
private const val MAX_ROUNDS = 3

/** What the route service came back with. */
internal sealed interface PlanAnswer {
    class Routes(
        val choices: List<RoadChoice>,
        /** In the order the routes go through them. */
        val stops: List<PlacePin>,
        /** The streets of the plan, with what was learned of them. */
        val streets: List<AvoidedStreet>,
    ) : PlanAnswer

    class Failed(
        val problem: Problem,
    ) : PlanAnswer
}

/** Where a request goes, asked with other streets each round. */
private class Way(
    val from: Point,
    val destination: PlacePin,
    val plan: RoadPlan,
    val best: Boolean,
) {
    val points = listOf(from) + plan.stops.map { it.point } + destination.point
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
) {
    /** [street] is one just picked, to avoid with those of the plan. */
    suspend fun routes(
        plan: RoadPlan,
        best: Boolean,
        street: FoundPlace?,
    ): PlanAnswer {
        val destination = plan.destination ?: return PlanAnswer.Failed(Problem.NoRoad)
        val from = here() ?: return PlanAnswer.Failed(Problem.NoLocation)
        val own = street?.let { withStreet(plan.streets, streets.whole(it)) } ?: plan.streets
        val way = Way(from, destination, plan, best)
        val away = own + streetsNear(state.value.keptStreets, own, way.points)
        val write: suspend (List<AvoidedStreet>) -> String? = { streets -> withContext(compute) { requestFor(way, streets) } }
        return offStreets(away, own.size, write) { request, streets -> once(way, request, streets) }
    }

    private suspend fun once(
        way: Way,
        request: String?,
        away: List<AvoidedStreet>,
    ): PlanAnswer {
        val answer = request?.let { service.route(it, bestOrder = way.best) }
        val bytes = answer?.bytes
        // With roads closed by the driver, it may be those that leave no way.
        val noRoad = if (away.isEmpty() && spots(way).isEmpty()) Problem.NoRoad else Problem.NoRoadAround
        return when {
            bytes != null -> withContext(compute) { read(bytes, way, away) }
            answer == null || answer.problem == RoadProblem.Nothing -> PlanAnswer.Failed(noRoad)
            else -> PlanAnswer.Failed(Problem.RoadService)
        }
    }

    private fun read(
        bytes: ByteArray,
        way: Way,
        away: List<AvoidedStreet>,
    ): PlanAnswer =
        try {
            val name = way.destination.name ?: placeText(way.destination.point)
            val stops = if (way.best) ordered(bytes, way.plan.stops) else way.plan.stops
            if (stops == null) {
                PlanAnswer.Failed(Problem.RoadService)
            } else {
                PlanAnswer.Routes(roadChoices(bytes.direct(), name, stops.map { Place(it.name, it.point) }, away), stops, away)
            }
        } catch (_: CoreException) {
            PlanAnswer.Failed(Problem.NoRoad)
        }

    /** The stops as the answer orders them. Null when it gives no order of them. */
    private fun ordered(
        bytes: ByteArray,
        stops: List<PlacePin>,
    ): List<PlacePin>? = inOrder(stops, roadStopOrder(bytes.direct(), stops.size.toUInt()).map { it.toInt() })

    private fun spots(way: Way): List<Point> = spotsToAvoid(way.plan.avoided, state.value.keptAvoided.map { it.point }, way.points)

    /** What to ask the route service, with the driver's choices. Null for a point off the Earth. */
    private fun requestFor(
        way: Way,
        away: List<AvoidedStreet>,
    ): String? =
        try {
            val stops = way.plan.stops.map { it.point }
            roadRouteRequest(way.from, stops, way.destination.point, state.value.preferences.routeOptions, spots(way), away)
        } catch (_: CoreException) {
            null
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
    return again as? PlanAnswer.Routes ?: PlanAnswer.Routes(clear.ifEmpty { answer.choices }, answer.stops, away.take(own))
}
