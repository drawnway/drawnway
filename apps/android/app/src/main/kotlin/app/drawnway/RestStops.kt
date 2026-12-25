package app.drawnway

import app.drawnway.core.Core
import app.drawnway.core.CoreException
import app.drawnway.core.NearbyKind
import app.drawnway.core.NearbyPlace
import app.drawnway.core.OpenState
import app.drawnway.core.RestStop
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.ZoneId

/** The list of places to take a break at, ahead along the route. */
data class RestState(
    /** The route the list is about. A list of another route is never shown. */
    val route: LoadedRoute? = null,
    val open: Boolean = false,
    val stops: List<RestStop> = emptyList(),
    val asking: Boolean = false,
    val failed: Boolean = false,
) {
    /** This, when it is about [shown], and nothing otherwise. */
    fun of(shown: LoadedRoute?): RestState = if (route != null && route.isStill(shown)) this else RestState()
}

/** The core, as far as this needs it. */
internal class RestCore(
    /** What to ask the map service for, from a distance along the route. Null with nothing ahead. */
    val query: suspend (Double) -> String?,
    /** The places of an answer. Null when it is not one. */
    val read: suspend (ByteArray, Double) -> List<RestStop>?,
)

/** The core of the session. A long answer is read off its thread, so no position waits for it. */
internal fun restCore(
    core: () -> Core?,
    dispatchers: DriveDispatchers,
    wallClock: () -> Long,
): RestCore {
    val lane = CoreLane(dispatchers.core, dispatchers.compute, core)
    return RestCore(
        query = { from -> lane.call { it.restQuery(from) } },
        read = { answer, from ->
            lane.call { held ->
                val now = localWeekTime(wallClock(), ZoneId.systemDefault())
                try {
                    held.restStops(answer.direct(), from, now.weekday, now.minute)
                } catch (_: CoreException) {
                    null
                }
            }
        },
    )
}

/** Rest areas and toilets ahead, asked of the map service only when the driver taps for them. */
internal class RestStops(
    private val state: MutableStateFlow<UiState>,
    private val scope: CoroutineScope,
    private val outside: NearbyOutside,
    private val core: RestCore,
) {
    private var asking: Job? = null

    /** Opens the list and fills it. */
    fun show() {
        val route = state.value.route ?: return
        asking?.cancel()
        state.update { it.copy(rest = RestState(route, open = true, asking = true)) }
        asking =
            scope.launch {
                val from = outside.remaining()?.let { (route.lengthMeters - it).coerceAtLeast(0.0) } ?: 0.0
                val query = core.query(from)
                // With nothing of the route left there is nothing to ask, which is no failure.
                val found = if (query == null) emptyList() else outside.ask(query)?.let { core.read(it, from) }
                state.update {
                    if (it.rest.route !== route) return@update it
                    it.copy(rest = it.rest.copy(stops = found.orEmpty(), asking = false, failed = found == null))
                }
            }
    }

    /** Shows one on the map, with what can be done there, and the list out of the way. */
    fun focus(
        stop: RestStop,
        name: String,
    ) {
        asking?.cancel()
        val open = if (stop.open == OpenState.UNKNOWN) emptyMap() else mapOf(stop.position to (stop.open == OpenState.OPEN))
        val place = NearbyPlace(name, NearbyKind.PARKING, stop.position, stop.distanceM, 0.0, null, null, null, null)
        state.update { it.copy(rest = RestState(), nearby = NearbyState(it.route, focus = place, openNow = open)) }
    }

    fun close() {
        asking?.cancel()
        state.update { it.copy(rest = RestState()) }
    }
}
