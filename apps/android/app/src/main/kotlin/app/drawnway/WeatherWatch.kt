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
            ask(route, now.remainingM)
            delay(WEATHER_EVERY_MS)
            now = drive.filterNotNull().first()
        }
    }

    /** A failure is silent: the next round asks again. */
    private suspend fun ask(
        route: LoadedRoute,
        remainingM: Double,
    ) {
        val behind = (route.lengthMeters - remainingM).coerceIn(0.0, route.lengthMeters)
        val line = if (behind > 0.0) splitAt(route.line, route.along, behind).second else route.line
        if (line.size < 2) return
        val seconds = route.seconds?.let { it * (route.lengthMeters - behind) / route.lengthMeters }
        val found = forecast(line, seconds) ?: return
        tell(found.ahead.map { it.copy(fromM = it.fromM + behind, toM = it.toM + behind) })
    }
}
