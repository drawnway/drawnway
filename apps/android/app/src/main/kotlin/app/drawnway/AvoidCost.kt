package app.drawnway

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
    private val free: suspend (RoadPlan) -> RoadChoice?,
) {
    private var job: Job? = null

    fun ask(plan: RoadPlan) {
        stop()
        val way = plan.chosen?.line ?: return
        // With nothing of the list around, it costs nothing and nothing is asked.
        val listed =
            state.value
                .refusedNow()
                .map { it.id }
                .toSet()
        if (state.value.avoidedHere(plan.waypoints(way), emptySet()).none { it.id in listed }) return
        job =
            scope.launch {
                val found = free(plan) ?: return@launch
                state.update { if (it.plan.choices === plan.choices) it.copy(plan = it.plan.copy(free = found)) else it }
            }
    }

    fun stop() {
        job?.cancel()
        job = null
    }
}
