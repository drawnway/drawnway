package app.drawnway

import app.drawnway.core.RefusedEntry
import app.drawnway.core.RoadChoice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val LEAST_S = 60.0
private const val LEAST_M = 100.0

/** What a route takes more than the one that keeps off nothing. Zero for what is not worth telling. */
data class AvoidCost(
    val seconds: Double,
    val meters: Double,
)

internal fun costOver(
    chosen: RoadChoice,
    free: RoadChoice?,
): AvoidCost? {
    if (free == null) return null
    // A time the service did not give is no time to compare.
    val timed = chosen.timeS > 0.0 && free.timeS > 0.0
    val seconds = if (timed) (chosen.timeS - free.timeS).takeIf { it >= LEAST_S } ?: 0.0 else 0.0
    val meters = (chosen.lengthM - free.lengthM).takeIf { it >= LEAST_M } ?: 0.0
    return if (seconds > 0.0 || meters > 0.0) AvoidCost(seconds, meters) else null
}

/** Asks what the way would be without the list, beside the routes already shown. Main thread. */
internal class AvoidCosts(
    private val state: MutableStateFlow<UiState>,
    private val scope: CoroutineScope,
    /** The ways of a plan with nothing of the list kept off, the one the service prefers first. */
    private val through: suspend (RoadPlan) -> List<BlockedWay>,
) {
    private var job: Job? = null

    /** [done] is told once nothing more will be found out. */
    fun ask(
        plan: RoadPlan,
        done: () -> Unit = {},
    ) {
        stop()
        if (!hasListedNear(plan)) return done()
        job =
            scope.launch {
                val found = through(plan)
                state.update { if (it.plan.asksAs(plan)) it.copy(plan = it.plan.withThrough(found, it)) else it }
                done()
            }
    }

    /** The list leaves no way at all: those through it are shown, for the driver to let one through. */
    suspend fun offerOnlyThrough(plan: RoadPlan) {
        val before = state.value
        val shown = plan.copy(choices = emptyList(), choosing = true, adding = false).withThrough(through(plan), state.value)
        if (shown.blocked.isEmpty()) return
        state.update { now ->
            // The driver went on to something else meanwhile.
            val waits = now.phase == before.phase && now.plan === before.plan && now.place == before.place && !now.findingRoad
            if (waits) now.copy(plan = shown, place = null, note = null) else now
        }
    }

    /** Whether anything of the list is around the way of this plan. */
    fun hasListedNear(plan: RoadPlan): Boolean {
        val way = plan.chosen?.line ?: return false
        // With nothing of the list around, it costs nothing and nothing is asked.
        val listed =
            state.value
                .refusedNow()
                .map { it.id }
                .toSet()
        return state.value.avoidedHere(plan.waypoints(way), emptySet()).any { it.id in listed }
    }

    fun stop() {
        job?.cancel()
        job = null
    }
}

private fun RoadPlan.withThrough(
    found: List<BlockedWay>,
    now: UiState,
): RoadPlan {
    val offer = found.toOffer(choices, now.refused.map { it.id }.toSet(), now.preferences.routeChoice)
    return copy(free = found.firstOrNull()?.choice, blocked = offer, looked = null)
}

/** Whether this plan asks for the same way. Its routes may have been put in another order meanwhile. */
private fun RoadPlan.asksAs(other: RoadPlan): Boolean =
    destination == other.destination && stops == other.stops && avoided == other.avoided && streets == other.streets
