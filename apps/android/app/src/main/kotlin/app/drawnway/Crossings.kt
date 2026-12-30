package app.drawnway

import app.drawnway.core.ChoiceFacts
import app.drawnway.core.ComfortFacts
import app.drawnway.core.Detour
import app.drawnway.core.Point
import app.drawnway.core.RoadChoice
import app.drawnway.core.RoadWay
import app.drawnway.core.comfortOrder
import app.drawnway.core.distinctWays
import app.drawnway.core.mostComfortableRoute
import app.drawnway.core.roadCrossingsRequest
import app.drawnway.core.roadMeanLanes
import app.drawnway.core.roadRequestAround
import app.drawnway.core.roadRequestBeside
import app.drawnway.core.roadRequestOffFastRoads
import app.drawnway.core.roadUnlitCrossings
import app.drawnway.nav.RoadService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The most times one question is asked again for a way with fewer crossings without a light. */
private const val MAX_TRIES = 3

/** The most routes shown to choose among. */
private const val MAX_SHOWN = 7

/** The times other ways are asked for, one request each. */
private const val MORE_ROUNDS = 5

/** The routes one request counts: more of them are too long together. */
private const val COUNTED_AT_ONCE = 3

/** A route with the spots of its crossings without a light, its short weaves and its mean lanes, null where not known. */
internal class Counted(
    val choice: RoadChoice,
    val entered: List<Entered>,
    val spots: List<Point>?,
    val weaves: UInt? = null,
    val lanes: Double? = null,
)

/** Asks for the way of a plan again, with the request written anew. */
internal typealias AskAgain = suspend (RoadPlan, (String) -> String?) -> OtherWays?

/**
 * Finds out about the routes being chosen among and looks for more of them. The crossings without a
 * light and the lanes are counted with one request for a few routes. For a comfortable route the way
 * is asked for again around those crossings, and then beside the roads already offered. The routes
 * are on the screen all the while, and any of them can be started.
 *
 * Used from the main thread only.
 */
internal class CrossingCounts(
    private val state: MutableStateFlow<UiState>,
    private val scope: CoroutineScope,
    private val service: RoadService,
    private val again: AskAgain = { _, _ -> null },
    /** Those of the ways found that stay out of what the driver keeps off, looked at where they really go. */
    private val clear: suspend (List<RoadChoice>) -> List<RoadChoice> = { it },
    /** The one of the routes to offer first where places on them flood. Null when that is not known. */
    private val driestOf: suspend (List<RoadChoice>, base: RoadChoice?) -> Driest? = { _, _ -> null },
    private val work: CoroutineDispatcher = Dispatchers.Default,
) {
    private var job: Job? = null

    /** Whether more ways than those of [plan] will be looked for. */
    fun looksFurther(plan: RoadPlan): Boolean {
        val preferences = state.value.preferences
        // The shortest way and one with curves are what was asked for: others would be neither.
        val open = preferences.routeChoice != RouteChoice.Shortest && preferences.routeChoice != RouteChoice.Curvy
        // Without the count no line of another way may be sent, which is what the privacy page says of that switch.
        val allowed = preferences.onlineLookups && preferences.unlitCounts
        return allowed && open && plan.stops.isEmpty()
    }

    /** [done] is told when nothing more will be changed in the routes. */
    fun count(
        plan: RoadPlan,
        done: (RoadPlan) -> Unit = {},
    ) {
        stop()
        val preferences = state.value.preferences
        val further = looksFurther(plan)
        if (!preferences.onlineLookups || !preferences.unlitCounts) return done(plan)
        job =
            scope.launch {
                val counted = counted(plan.choices, plan.entered)
                state.update { it.copy(plan = it.plan.counted(plan.choices, counted)) }
                val shown = plan.withCounts(counted)
                done(if (preferences.crossesAtLights || further) improve(shown, counted, preferences) else shown)
            }
    }

    private suspend fun improve(
        plan: RoadPlan,
        first: List<Counted>,
        preferences: Preferences,
    ): RoadPlan {
        state.update { it.copy(plan = it.plan.improving(plan.choices, true)) }
        val met = mutableListOf<Counted>()
        val best = if (preferences.crossesAtLights) aroundCrossings(plan, first, preferences.lightDetour.detour, met) else first
        val more = if (looksFurther(plan)) moreWays(plan, best, met, preferences) else best
        val found = keptClear(more, plan.choices, clear)
        val sorted = if (preferences.routeChoice == RouteChoice.Comfortable) byComfort(found) else found
        val driest = driestOf(sorted.map { it.choice }, plan.choices.firstOrNull())
        val floods = (plan.floods + driest?.floods.orEmpty()).distinct()
        val drier = if (driest == null) plan.drier else driest.choice.takeIf { driest.drier }
        val ordered = sorted.withDriestFirst(plan, driest)
        val wetter = plan.wetterWith(driest)
        val improved = plan.withRoutes(ordered).copy(floods = floods, drier = drier, wetter = wetter)
        state.update { now ->
            // The driver may have moved on to other routes, which is not undone.
            if (now.plan.choices ===
                plan.choices
            ) {
                now.copy(plan = now.plan.withRoutes(ordered).copy(floods = floods, drier = drier, wetter = wetter))
            } else {
                now
            }
        }
        return improved
    }

    /** The routes with the one that has the fewest crossings without a light first. All those met on the way go to [met]. */
    private suspend fun aroundCrossings(
        plan: RoadPlan,
        first: List<Counted>,
        detour: Detour,
        met: MutableList<Counted>,
    ): List<Counted> =
        fewerCrossings(first, bestOf = { routes -> withContext(work) { mostComfortable(routes, detour) } }) { spots ->
            val answer = again(plan) { roadRequestAround(it, spots) }
            answer?.let { counted(it.choices, it.entered) }.orEmpty().also { met += it }
        }

    /** [kept] and the ways different from them, out of those already [met] and of a few more questions. */
    private suspend fun moreWays(
        plan: RoadPlan,
        kept: List<Counted>,
        met: List<Counted>,
        preferences: Preferences,
    ): List<Counted> {
        val offered =
            waysBeside(distinct(kept + (met - kept.toSet()), kept.size), (kept + met).distinct(), ::distinct) { round, files ->
                val offFast = round == 0 && preferences.routeChoice != RouteChoice.Fastest
                again(plan) { (if (offFast) roadRequestOffFastRoads(it) else null) ?: roadRequestBeside(it, files) }
            }
        val known = kept.toSet() + met
        val (told, untold) = offered.partition { it in known }
        return told + untold.chunked(COUNTED_AT_ONCE).flatMap { some -> counted(some.map { it.choice }, some.map { it.entered }) }
    }

    private suspend fun distinct(
        routes: List<Counted>,
        kept: Int,
    ): List<Counted> =
        withContext(work) {
            val ways = routes.map { RoadWay(it.choice.gpx, it.choice.timeS) }
            distinctWays(ways, kept.toUInt()).mapNotNull { routes.getOrNull(it.toInt()) }
        }

    private suspend fun byComfort(routes: List<Counted>): List<Counted> =
        withContext(work) {
            val facts = routes.map { factsOf(it.choice, it.spots?.size, it.lanes) }
            comfortOrder(facts).mapNotNull { routes.getOrNull(it.toInt()) }
        }

    private suspend fun counted(
        choices: List<RoadChoice>,
        entered: List<List<Entered>>,
    ): List<Counted> {
        val files = choices.map { it.gpx }
        val request = withContext(work) { roadCrossingsRequest(files) }
        val answer = request?.let { service.match(it).bytes }
        val lanes = answer?.let { withContext(work) { roadMeanLanes(it.direct(), files) } }
        val spots =
            answer
                ?.takeIf { state.value.preferences.unlitCounts }
                ?.let { withContext(work) { roadUnlitCrossings(it.direct(), files) } }
        return choices.mapIndexed { at, choice ->
            val found = spots?.getOrNull(at)
            Counted(choice, entered.getOrNull(at).orEmpty(), found?.spots, found?.weaves, lanes?.getOrNull(at))
        }
    }

    /** The choice was made or dropped: the request must not hold up the ones of the drive. */
    fun stop() {
        job?.cancel()
        job = null
        state.update { if (it.plan.improving) it.copy(plan = it.plan.copy(improving = false)) else it }
    }
}

/** What the core compares routes by. */
internal fun factsOf(
    choice: RoadChoice,
    unlit: Int?,
    lanes: Double?,
): ChoiceFacts =
    with(choice) {
        ChoiceFacts(timeS, lengthM, turns, hasHighway, hasToll, hasFerry, unlit?.toUInt(), bendsM, lanes, straight)
    }

private fun mostComfortable(
    routes: List<Counted>,
    detour: Detour,
): Int? {
    val facts = routes.map { ComfortFacts(it.choice.timeS, it.spots?.size?.toUInt(), it.weaves) }
    return mostComfortableRoute(facts, detour)?.toInt()
}

/**
 * The routes with the one that has the fewest crossings without a light first. While the best has
 * any, [ask] looks for a way around all those met so far, a few times at most.
 */
internal suspend fun fewerCrossings(
    first: List<Counted>,
    tries: Int = MAX_TRIES,
    bestOf: suspend (List<Counted>) -> Int?,
    ask: suspend (List<Point>) -> List<Counted>,
): List<Counted> {
    var routes = first
    val met = mutableListOf<Point>()
    var best = bestOf(routes)?.let(routes::getOrNull)
    var last = best
    var left = tries
    while (left > 0 && !last?.spots.isNullOrEmpty()) {
        met += last?.spots.orEmpty()
        val more = ask(met.toList())
        routes = routes + more
        best = bestOf(routes)?.let(routes::getOrNull)
        // The next question goes around what the newest answer met, better or not.
        last = bestOf(more)?.let(more::getOrNull)
        left--
    }
    val ahead = best ?: return routes.take(MAX_SHOWN)
    return (listOf(ahead) + first.filter { it !== ahead }).take(MAX_SHOWN)
}

/**
 * [first] and the ways different from them, until there are enough to choose among or a few questions
 * were asked. Each question is for a way beside every one [met] so far. Those left out count too: a
 * way the service is not told of comes back as its next answer, and the question is lost. It ends
 * early when the service has nothing new: the same question would only be asked again.
 */
internal suspend fun waysBeside(
    first: List<Counted>,
    met: List<Counted>,
    distinct: suspend (List<Counted>, Int) -> List<Counted>,
    ask: suspend (round: Int, files: List<ByteArray>) -> OtherWays?,
): List<Counted> {
    var offered = first
    val files = met.map { it.choice.gpx }.toMutableList()
    var round = 0
    while (round < MORE_ROUNDS && offered.size < MAX_SHOWN) {
        val answer = ask(round, files.toList())
        val fresh = answer?.met.orEmpty().filter { way -> files.none { it.contentEquals(way) } }
        // The first question is of another kind than the ones after it, which may still find a way.
        if (fresh.isEmpty() && round > 0) break
        files += fresh
        val more = answer?.run { choices.mapIndexed { at, choice -> Counted(choice, entered.getOrNull(at).orEmpty(), null) } }
        offered = distinct(offered + more.orEmpty(), offered.size)
        round++
    }
    return offered
}

/** [routes] without those that [clear] leaves out. The ones already [offered] were looked at before. */
internal suspend fun keptClear(
    routes: List<Counted>,
    offered: List<RoadChoice>,
    clear: suspend (List<RoadChoice>) -> List<RoadChoice>,
): List<Counted> {
    fun Counted.isIn(choices: List<RoadChoice>) = choices.any { it === choice }

    val allowed = clear(routes.filterNot { it.isIn(offered) }.map { it.choice })
    return routes.filter { it.isIn(offered) || it.isIn(allowed) }
}

/** The [driest] of these first. With no answer about those now found, the one that was first for being drier stays first. */
internal fun List<Counted>.withDriestFirst(
    plan: RoadPlan,
    driest: Driest?,
): List<Counted> {
    val wanted = driest?.choice ?: plan.choices.firstOrNull().takeIf { plan.floods.isNotEmpty() }
    val (first, rest) = partition { it.choice === wanted }
    return first + rest
}

/** Those known to flood more, by what [driest] tells, and by what was known of one it did not look at. */
internal fun RoadPlan.wetterWith(driest: Driest?): List<RoadChoice> =
    wetter.filter { known -> driest?.among.orEmpty().none { it === known } } + driest?.wetter.orEmpty()

/** The plan with these routes in place of its own. The one the driver selected stays selected. */
internal fun RoadPlan.withRoutes(routes: List<Counted>): RoadPlan {
    val picked = chosen.takeIf { byDriver || selected != 0 }
    val left = picked != null && routes.none { it.choice === picked }
    // It keeps its place in the list, and the last of the others gives way.
    val others = if (left) routes.take(MAX_SHOWN - 1) else routes
    val choices = others.map { it.choice } + listOfNotNull(picked.takeIf { left })
    return copy(
        choices = choices,
        selected = choices.indexOfFirst { it === picked }.coerceAtLeast(0),
        unlit = others.map { it.spots?.size } + if (left) listOf(unlit.getOrNull(selected)) else emptyList(),
        lanes = others.map { it.lanes } + if (left) listOf(lanes.getOrNull(selected)) else emptyList(),
        entered = others.map { it.entered } + if (left) listOf(entered.getOrNull(selected).orEmpty()) else emptyList(),
        improving = false,
    )
}

internal fun RoadPlan.improving(
    of: List<RoadChoice>,
    on: Boolean,
): RoadPlan = if (choices === of) copy(improving = on) else this

/** The plan with what was counted of [of], unless it has moved on to other routes. */
internal fun RoadPlan.counted(
    of: List<RoadChoice>,
    counts: List<Counted>,
): RoadPlan = if (choices === of) withCounts(counts) else this

private fun RoadPlan.withCounts(counts: List<Counted>) = copy(unlit = counts.map { it.spots?.size }, lanes = counts.map { it.lanes })
