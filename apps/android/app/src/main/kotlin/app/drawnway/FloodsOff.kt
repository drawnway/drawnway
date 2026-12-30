package app.drawnway

import app.drawnway.core.FloodPlace
import app.drawnway.core.FloodedWay
import app.drawnway.core.Floods
import app.drawnway.core.RoadChoice
import app.drawnway.core.driestWay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** A way around one place that floods may lead into the next one: that is looked at once more, and no further. */
private const val FLOOD_ROUNDS = 2

/** The routes wait no longer than this for the weather. */
private const val PATIENCE_MS = 4_000L

/**
 * Finds what floods on the routes offered, for the driver who stays off such places. Not while
 * driving: the new way must not wait for it.
 */
internal class FloodsOff(
    private val state: StateFlow<UiState>,
    private val find: suspend (List<FloodWay>) -> List<WayFloods>?,
) {
    val wanted: Boolean
        get() = with(state.value) { preferences.avoidFloods && preferences.onlineLookups && phase != Phase.Driving }

    /**
     * For each of [choices], by the weather on the way of [base], which was asked for already when
     * it was looked at before. Null when it is not known, or does not matter.
     */
    suspend fun on(
        choices: List<RoadChoice>,
        base: RoadChoice?,
    ): List<Floods>? {
        if (!wanted) return null
        val ways = (listOfNotNull(base) + choices).map { FloodWay(it.line, it.timeS.takeIf { s -> s > 0 }, it.lengthM) }
        return withTimeoutOrNull(PATIENCE_MS) { find(ways) }?.map { it.floods }?.takeLast(choices.size)
    }

    /** The one of [choices] to offer first: the first one, unless it floods and another is much drier. Null when it is not known. */
    suspend fun driestOf(
        choices: List<RoadChoice>,
        base: RoadChoice?,
    ): Driest? =
        on(choices, base)?.let(choices::zip)?.let { ways ->
            ways.getOrNull(driest(ways))?.let { Driest(it.first, ways.placesMet(), ways.othersFloodMore(it), ways.wetterThan(it)) }
        }
}

/** The route to offer first, and the places that flood on all those looked at. */
internal class Driest(
    val choice: RoadChoice,
    val floods: List<FloodPlace>,
    /** Another one floods more, which is worth telling. */
    val drier: Boolean = false,
    /** Those that flood more than it. */
    val wetter: List<RoadChoice> = emptyList(),
)

/**
 * [answer] with the way first that floods least, when the first one floods. While none that is no
 * unreasonable detour is dry, [around] is asked for one off the places met so far. No route offered
 * is taken away, and with nothing better they stay as they are.
 */
internal suspend fun driestFirst(
    answer: PlanAnswer.Routes,
    floodsOn: suspend (List<RoadChoice>, base: RoadChoice?) -> List<Floods>?,
    rounds: Int = FLOOD_ROUNDS,
    around: suspend (List<FloodPlace>) -> PlanAnswer?,
): PlanAnswer.Routes {
    var ways = floodsOn(answer.choices, null)?.let(answer.choices::zip) ?: return answer
    // The next question goes around what the newest answer met, better or not.
    var last = ways.firstOrNull()?.second ?: return answer
    var left = rounds
    while (left > 0 && last.ahead.isNotEmpty() && ways[driest(ways)].second.ahead.isNotEmpty()) {
        val found = (around(ways.placesMet()) as? PlanAnswer.Routes)?.choices.orEmpty()
        val floods = if (found.isEmpty()) null else floodsOn(found, answer.choices.first())
        if (floods == null) break
        ways = ways + found.zip(floods)
        last = floods.first()
        left--
    }
    val best = ways[driest(ways)]
    val first = best.first
    return answer.with(
        choices = listOf(first) + answer.choices.filter { it !== first },
        floods = ways.placesMet(),
        // Only against those in the list: one met on the way to them tells the driver nothing.
        wetter = ways.wetterThan(best),
        drier = first.takeIf { ways.filter { way -> answer.choices.any { it === way.first } }.othersFloodMore(best) },
    )
}

private fun List<Pair<RoadChoice, Floods>>.wetterThan(best: Pair<RoadChoice, Floods>): List<RoadChoice> =
    filter { it.second.floodedM > best.second.floodedM }.map { it.first }

/** Whether [best] floods least of these, and not just as much as all of them. */
private fun List<Pair<RoadChoice, Floods>>.othersFloodMore(best: Pair<RoadChoice, Floods>): Boolean =
    none { it.second.floodedM < best.second.floodedM } && any { it.second.floodedM > best.second.floodedM }

private fun driest(ways: List<Pair<RoadChoice, Floods>>): Int =
    driestWay(ways.map { (choice, floods) -> FloodedWay(choice.timeS, floods.floodedM) }).toInt()

private fun List<Pair<RoadChoice, Floods>>.placesMet(): List<FloodPlace> =
    flatMap { it.second.places }.filter { it.driven.isNotEmpty() }.distinct()

/**
 * The way [kept] off the places that flood, unless it runs along a street to avoid and [other], which
 * may flood, does not, or it is too long a detour from that one. A way through a place that floods
 * is better than none, and a dry one in hand, which [took] so long, waits only so long for the other.
 */
internal suspend fun dryOrClear(
    kept: PlanAnswer.Routes?,
    took: Duration = Duration.ZERO,
    other: suspend () -> PlanAnswer,
): PlanAnswer {
    val dry = kept?.takeIf { it.isClear() }
    // The router on the phone cannot be stopped, and the other way takes it about as long.
    if (dry != null && took * 2 > PATIENCE_MS.milliseconds) return dry
    val found = (if (dry == null) other() else withTimeoutOrNull(PATIENCE_MS) { other() }) ?: return kept ?: other()
    val usual = (found as? PlanAnswer.Routes)?.takeIf { it.isClear() }
    val better = usual != null && dry?.isWorthIt(usual.choices.minOf { choice -> choice.timeS }) != true
    return if (kept == null || better) found else kept
}

private fun PlanAnswer.Routes.isClear(): Boolean = choices.any { it.stillAlong.isEmpty() }

/** Whether the driver would be offered the first of these to stay dry, against one that takes [usualS]. */
private fun PlanAnswer.Routes.isWorthIt(usualS: Double): Boolean =
    driestWay(listOf(FloodedWay(usualS, 1.0), FloodedWay(choices.first().timeS, 0.0))) == 1u

/** The places a new way on the road keeps off. A driver who picked a way that floods more is not led off it. */
internal fun RoadPlan.floodsToKeepOff(): List<FloodPlace> = if (byDriver && wetter.any { it === chosen }) emptyList() else floods
