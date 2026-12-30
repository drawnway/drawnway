package app.drawnway

import android.util.Log
import app.drawnway.core.CoreException
import app.drawnway.core.LitShare
import app.drawnway.core.betterLitRoute
import app.drawnway.core.isNight
import app.drawnway.core.litQuery
import app.drawnway.core.litShare
import app.drawnway.nav.RoadService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "LitChoices"

/**
 * At night, asks how much of each route being chosen among has street lights, and marks the one
 * clearly better lit. It is chosen too only for a driver who asked for that in the settings and
 * has not picked another. Without every answer nothing is said.
 *
 * Used from the main thread only.
 */
internal class LitChoices(
    private val state: MutableStateFlow<UiState>,
    private val scope: CoroutineScope,
    private val service: RoadService,
    private val work: CoroutineDispatcher = Dispatchers.Default,
    private val wallClock: () -> Long = System::currentTimeMillis,
) {
    private var job: Job? = null

    fun ask(plan: RoadPlan) {
        stop()
        val preferences = state.value.preferences
        if (!preferences.onlineLookups || !preferences.litStreets) return
        val from =
            plan.choices
                .firstOrNull()
                ?.line
                ?.firstOrNull() ?: return
        job =
            scope.launch {
                val now = wallClock()
                if (!isNight(from.lat, from.lng, now)) return@launch
                // One question of the map each. Of only some of them none could be called the better lit.
                val shares = plan.choices.map { shareOf(it.gpx) ?: return@launch }
                val best = betterLitRoute(shares, from, now) ?: return@launch
                state.update { it.copy(plan = it.plan.wellLitAt(plan, best.toInt(), it.preferences.preferLit)) }
            }
    }

    /** The choice was made or dropped: the requests must not hold up the ones of the drive. */
    fun stop() {
        job?.cancel()
        job = null
    }

    private suspend fun shareOf(gpx: ByteArray): LitShare? =
        try {
            val query = withContext(work) { litQuery(gpx.direct()) }
            val answer = query?.let { service.beside(it).bytes }
            answer?.let { withContext(work) { litShare(gpx.direct(), it.direct()) } }
        } catch (e: CoreException) {
            Log.w(TAG, "The street lights of a route cannot be read", e)
            null
        }
}

/**
 * The plan with the better lit route of [asked] marked, unless it has moved on to other routes.
 * With [take] it is selected as well, unless the driver picked one while the map was asked, or
 * another goes first because it floods less.
 */
internal fun RoadPlan.wellLitAt(
    asked: RoadPlan,
    index: Int,
    take: Boolean = false,
): RoadPlan {
    if (choices !== asked.choices) return this
    val marked = copy(wellLit = choices.getOrNull(index))
    val open = !byDriver && drier == null
    return if (take && open && selected == asked.selected) marked.selecting(index) else marked
}
