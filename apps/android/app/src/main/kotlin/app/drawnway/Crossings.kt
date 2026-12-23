package app.drawnway

import app.drawnway.core.RoadChoice
import app.drawnway.core.roadCrossingCounts
import app.drawnway.core.roadCrossingsRequest
import app.drawnway.nav.RoadService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Counts the crossings and turns without a light of the routes being chosen among, with one
 * request for all of them. Without an answer the counts stay unknown and nothing is said.
 *
 * Used from the main thread only.
 */
internal class CrossingCounts(
    private val state: MutableStateFlow<UiState>,
    private val scope: CoroutineScope,
    private val service: RoadService,
    private val work: CoroutineDispatcher = Dispatchers.Default,
) {
    private var job: Job? = null

    fun count(plan: RoadPlan) {
        stop()
        val preferences = state.value.preferences
        if (!preferences.onlineLookups || !preferences.unlitCounts) return
        val files = plan.choices.map { it.gpx }
        job =
            scope.launch {
                val request = withContext(work) { roadCrossingsRequest(files) } ?: return@launch
                val answer = service.match(request).bytes ?: return@launch
                val counts = withContext(work) { roadCrossingCounts(answer.direct(), files) }
                state.update { it.copy(plan = it.plan.counted(plan.choices, counts.map { count -> count?.toInt() })) }
            }
    }

    /** The choice was made or dropped: the request must not hold up the ones of the drive. */
    fun stop() {
        job?.cancel()
        job = null
    }
}

/** The plan with the counts of [of], unless it has moved on to other routes. */
internal fun RoadPlan.counted(
    of: List<RoadChoice>,
    counts: List<Int?>,
): RoadPlan = if (choices === of) copy(unlit = counts) else this
