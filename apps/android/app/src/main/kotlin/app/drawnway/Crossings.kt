package app.drawnway

import app.drawnway.core.ComfortFacts
import app.drawnway.core.Detour
import app.drawnway.core.Point
import app.drawnway.core.RoadChoice
import app.drawnway.core.mostComfortableRoute
import app.drawnway.core.roadCrossingsRequest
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
private const val MAX_SHOWN = 3

/** A route with the spots of its crossings without a light and its short weaves, null where not known. */
internal class Counted(
    val choice: RoadChoice,
    val entered: List<Entered>,
    val spots: List<Point>?,
    val weaves: UInt? = null,
)

/**
 * Counts the crossings and turns without a light of the routes being chosen among, with one
 * request for all of them. For a comfortable route the way is then asked for again around those
 * of the best one, a few times, and the one with the fewest goes first. The routes are on the
 * screen all the while, and any of them can be started.
 *
 * Used from the main thread only.
 */
internal class CrossingCounts(
    private val state: MutableStateFlow<UiState>,
    private val scope: CoroutineScope,
    private val service: RoadService,
    /** Asks for the way of a plan again, off the roads that lead into these spots. */
    private val around: suspend (RoadPlan, List<Point>) -> PlanAnswer.Routes? = { _, _ -> null },
    private val work: CoroutineDispatcher = Dispatchers.Default,
) {
    private var job: Job? = null

    /** [done] is told when nothing more will be changed in the routes. */
    fun count(
        plan: RoadPlan,
        done: (RoadPlan) -> Unit = {},
    ) {
        stop()
        val preferences = state.value.preferences
        if (!preferences.onlineLookups || !preferences.unlitCounts) return done(plan)
        job =
            scope.launch {
                val counted = counted(plan.choices, plan.entered)
                val shown = show(plan, counted)
                done(if (preferences.crossesAtLights) improve(shown, counted, preferences.lightDetour.detour) else shown)
            }
    }

    private suspend fun improve(
        plan: RoadPlan,
        first: List<Counted>,
        detour: Detour,
    ): RoadPlan {
        state.update { it.copy(plan = it.plan.improving(plan.choices, true)) }
        val found =
            fewerCrossings(first, bestOf = { routes -> withContext(work) { mostComfortable(routes, detour) } }) { spots ->
                around(plan, spots)?.let { counted(it.choices, it.entered) }.orEmpty()
            }
        val improved = plan.withRoutes(found)
        state.update { now ->
            // The driver may have picked one, or moved on to other routes: neither is undone.
            if (now.plan.choices === plan.choices) now.copy(plan = now.plan.withRoutes(found)) else now
        }
        return improved
    }

    private suspend fun counted(
        choices: List<RoadChoice>,
        entered: List<List<Entered>>,
    ): List<Counted> {
        val files = choices.map { it.gpx }
        val request = withContext(work) { roadCrossingsRequest(files) }
        val answer = request?.let { service.match(it).bytes }
        val spots = answer?.let { withContext(work) { roadUnlitCrossings(it.direct(), files) } }
        return choices.mapIndexed { at, choice ->
            val found = spots?.getOrNull(at)
            Counted(choice, entered.getOrNull(at).orEmpty(), found?.spots, found?.weaves)
        }
    }

    private fun show(
        plan: RoadPlan,
        counted: List<Counted>,
    ): RoadPlan {
        val counts = counted.map { it.spots?.size }
        state.update { it.copy(plan = it.plan.counted(plan.choices, counts)) }
        return plan.copy(unlit = counts)
    }

    /** The choice was made or dropped: the request must not hold up the ones of the drive. */
    fun stop() {
        job?.cancel()
        job = null
    }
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

/** The plan with these routes in place of its own. The one the driver selected stays selected. */
internal fun RoadPlan.withRoutes(routes: List<Counted>): RoadPlan {
    val picked = chosen.takeIf { selected != 0 }
    val left = picked != null && routes.none { it.choice === picked }
    // It keeps its place in the list, and the last of the others gives way.
    val others = if (left) routes.take(MAX_SHOWN - 1) else routes
    val choices = others.map { it.choice } + listOfNotNull(picked.takeIf { left })
    return copy(
        choices = choices,
        selected = choices.indexOfFirst { it === picked }.coerceAtLeast(0),
        unlit = others.map { it.spots?.size } + if (left) listOf(unlit.getOrNull(selected)) else emptyList(),
        entered = others.map { it.entered } + if (left) listOf(entered.getOrNull(selected).orEmpty()) else emptyList(),
        improving = false,
    )
}

internal fun RoadPlan.improving(
    of: List<RoadChoice>,
    on: Boolean,
): RoadPlan = if (choices === of) copy(improving = on) else this

/** The plan with the counts of [of], unless it has moved on to other routes. */
internal fun RoadPlan.counted(
    of: List<RoadChoice>,
    counts: List<Int?>,
): RoadPlan = if (choices === of) copy(unlit = counts) else this
