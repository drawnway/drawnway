package app.drawnway

import android.util.Log
import app.drawnway.core.CoreException
import app.drawnway.core.Point
import app.drawnway.core.WeatherAhead
import app.drawnway.core.weatherAlong
import app.drawnway.core.weatherRequest
import app.drawnway.nav.RoadService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

private const val TAG = "RouteWeather"
private const val MS_PER_SECOND = 1_000L

/** Asks what weather a driver who leaves now meets along a line. Null when there is no answer. */
internal fun weatherOf(
    service: RoadService,
    compute: CoroutineDispatcher,
    nowMs: () -> Long = System::currentTimeMillis,
): suspend (List<Point>, Double?) -> List<WeatherAhead>? =
    { line, seconds ->
        try {
            val request = withContext(compute) { weatherRequest(line) }
            service.forecast(request).bytes?.let {
                withContext(compute) { weatherAlong(it.direct(), line, nowMs() / MS_PER_SECOND, seconds) }
            }
        } catch (e: CoreException) {
            Log.w(TAG, "A route has no forecast (${e.javaClass.simpleName})")
            null
        }
    }
