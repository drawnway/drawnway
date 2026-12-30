package app.drawnway

import app.drawnway.core.FloodPlace
import app.drawnway.core.FloodedWay
import app.drawnway.core.Floods
import app.drawnway.core.RoadChoice
import app.drawnway.core.driestWay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull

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

    /** For each of [choices]. Null when it is not known, or does not matter. */
    suspend fun on(choices: List<RoadChoice>): List<Floods>? {
        if (!wanted) return null
        val ways = choices.map { FloodWay(it.line, it.timeS.takeIf { s -> s > 0 }, it.lengthM) }
        return withTimeoutOrNull(PATIENCE_MS) { find(ways) }?.map { it.floods }
    }

    /** Which of [choices] to offer first: the first one, unless it floods and another is much drier. */
    suspend fun driestOf(choices: List<RoadChoice>): Int = on(choices)?.let { driest(choices.zip(it)) } ?: 0
}

/**
 * [answer] with the way first that floods least, when the first one floods. While none that is no
 * unreasonable detour is dry, [around] is asked for one off the places met so far. No route offered
 * is taken away, and with nothing better they stay as they are.
 */
internal suspend fun driestFirst(
    answer: PlanAnswer.Routes,
    floodsOn: suspend (List<RoadChoice>) -> List<Floods>?,
    rounds: Int = FLOOD_ROUNDS,
    around: suspend (List<FloodPlace>) -> PlanAnswer?,
): PlanAnswer.Routes {
    var ways = floodsOn(answer.choices)?.let(answer.choices::zip) ?: return answer
    // The next question goes around what the newest answer met, better or not.
    var last = ways.firstOrNull()?.second ?: return answer
    var left = rounds
    while (left > 0 && last.ahead.isNotEmpty() && ways[driest(ways)].second.ahead.isNotEmpty()) {
        val found = (around(ways.placesMet()) as? PlanAnswer.Routes)?.choices.orEmpty()
        val floods = if (found.isEmpty()) null else floodsOn(found)
        if (floods == null) break
        ways = ways + found.zip(floods)
        last = floods.first()
        left--
    }
    val first = ways[driest(ways)].first
    return answer.with(choices = listOf(first) + answer.choices.filter { it !== first }, floods = ways.placesMet())
}

private fun driest(ways: List<Pair<RoadChoice, Floods>>): Int =
    driestWay(ways.map { (choice, floods) -> FloodedWay(choice.timeS, floods.ahead) }).toInt()

private fun List<Pair<RoadChoice, Floods>>.placesMet(): List<FloodPlace> =
    flatMap { it.second.places }.filter { it.driven.isNotEmpty() }.distinct()
