package app.drawnway

import app.drawnway.core.DriveState
import app.drawnway.core.Forecast
import app.drawnway.core.Point
import app.drawnway.core.WeatherAhead
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** A forecast goes stale on a long trip. */
internal const val WEATHER_EVERY_MS = 30 * 60_000L

/** With no answer, as in a garage at the start of a trip. */
internal const val WEATHER_AGAIN_MS = 3 * 60_000L

/** The forecast is of a dozen places. Over a longer line they lie too far apart to say where the rain begins. */
private const val LOOK_AHEAD_M = 150_000.0

/** The line of this route from one distance along it to another. */
private fun LoadedRoute.between(
    from: Double,
    to: Double,
): List<Point> {
    val head = if (to < lengthMeters) splitAt(line, along, to).first else line
    if (from <= 0.0) return head
    val headAlong = if (head.size < line.size || to < lengthMeters) along.take(head.size - 1) + to else along
    return splitAt(head, headAlong, from).second
}

/** The part of a route whose weather is of use, and how much of the route lies behind it. */
internal class PartAhead(
    val line: List<Point>,
    val seconds: Double?,
    val lengthM: Double,
    val behindM: Double,
)

internal fun LoadedRoute.partAhead(remainingM: Double): PartAhead {
    val behind = (lengthMeters - remainingM).coerceIn(0.0, lengthMeters)
    val end = minOf(lengthMeters, behind + LOOK_AHEAD_M)
    return PartAhead(between(behind, end), seconds?.let { it * (end - behind) / lengthMeters }, end - behind, behind)
}

/** Whether dangerous weather ahead is told: asked for, and road alerts not all off. */
internal val Preferences.tellsWeather: Boolean get() = weatherAhead && roadAlerts

/** The route whose weather is to be asked for now. None keeps everything on the device. */
private fun UiState.weatherRoute(): LoadedRoute? =
    route?.takeIf { phase == Phase.Driving && !paused && !demo && !freeDrive && it.toPlace == null && preferences.tellsWeather }

/** Has the dangerous weather ahead told during every trip on a route. */
internal fun CoroutineScope.tellWeather(
    state: Flow<UiState>,
    drive: Flow<DriveState?>,
    weather: RouteWeather,
    tell: (List<WeatherAhead>) -> Unit,
) = launch { WeatherWatch(state, drive, weather.forecast, tell).follow() }

/** Asks for the weather ahead during a trip on a route, for the core to tell of what is dangerous. */
internal class WeatherWatch(
    private val state: Flow<UiState>,
    private val drive: Flow<DriveState?>,
    /** Null when there is no answer. */
    private val forecast: suspend (List<Point>, Double?) -> Forecast?,
    /** The stretches, in meters along the whole route. */
    private val tell: (List<WeatherAhead>) -> Unit,
) {
    suspend fun follow() {
        state
            .map { it.weatherRoute() }
            .distinctUntilChangedBy { it?.load }
            .collectLatest { route -> if (route != null) watch(route) }
    }

    private suspend fun watch(route: LoadedRoute) {
        // The position held now may be of the route before: the next one is of this route.
        var now = drive.drop(1).filterNotNull().first()
        while (true) {
            delay(if (ask(route, now.remainingM)) WEATHER_EVERY_MS else WEATHER_AGAIN_MS)
            now = drive.filterNotNull().first()
        }
    }

    /** Whether there was an answer. A failure is silent: it is asked again soon. */
    private suspend fun ask(
        route: LoadedRoute,
        remainingM: Double,
    ): Boolean {
        val part = route.partAhead(remainingM)
        if (part.line.size < 2) return true
        val found = forecast(part.line, part.seconds) ?: return false
        val behind = part.behindM
        tell(found.ahead.map { it.copy(fromM = it.fromM + behind, certainM = it.certainM + behind, toM = it.toM + behind) })
        return true
    }
}
