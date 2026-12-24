package app.drawnway

import app.drawnway.core.Core
import app.drawnway.core.CoreException
import app.drawnway.core.RestStop
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

/** The core of the session. All of it runs on [on], the thread of the core. */
internal fun restCore(
    core: () -> Core?,
    on: CoroutineDispatcher,
    wallClock: () -> Long,
): RestCore =
    RestCore(
        query = { from -> withContext(on) { core()?.restQuery(from) } },
        read = { answer, from ->
            withContext(on) {
                val now = localWeekTime(wallClock(), ZoneId.systemDefault())
                try {
                    core()?.restStops(answer.direct(), from, now.weekday, now.minute)
                } catch (_: CoreException) {
                    null
                }
            }
        },
    )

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
                val answer = core.query(from)?.let { outside.ask(it) }
                val found = answer?.let { core.read(it, from) }
                state.update {
                    if (it.rest.route !== route) return@update it
                    it.copy(rest = it.rest.copy(stops = found.orEmpty(), asking = false, failed = found == null))
                }
            }
    }

    fun close() {
        asking?.cancel()
        state.update { it.copy(rest = RestState()) }
    }
}
