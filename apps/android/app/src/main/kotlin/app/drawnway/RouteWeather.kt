package app.drawnway

import android.util.Log
import app.drawnway.core.CoreException
import app.drawnway.core.Forecast
import app.drawnway.core.Point
import app.drawnway.core.WarningQuestion
import app.drawnway.core.WarningReply
import app.drawnway.core.WarningSource
import app.drawnway.core.Warnings
import app.drawnway.core.warningQuestions
import app.drawnway.core.warningsAlong
import app.drawnway.core.weatherAlong
import app.drawnway.core.weatherRequest
import app.drawnway.nav.RoadService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

private const val TAG = "RouteWeather"
private const val MS_PER_SECOND = 1_000L

/** The weather met along a line by who leaves now and takes so many seconds, when that is known. */
class RouteWeather(
    /** Null when there is no answer. */
    val forecast: suspend (List<Point>, Double?) -> Forecast? = { _, _ -> null },
    /** The official warnings. Null where no service of theirs is known. */
    val warnings: suspend (List<Point>, Double?) -> Warnings? = { _, _ -> null },
    /** Only of the services that give all their warnings at once, and so learn no place. */
    val openWarnings: suspend (List<Point>, Double?) -> Warnings? = { _, _ -> null },
)

internal fun weatherOf(
    service: RoadService,
    compute: CoroutineDispatcher,
    nowMs: () -> Long = System::currentTimeMillis,
): RouteWeather {
    val forecasts = Remembered(nowMs)
    val told = Remembered(nowMs)
    val warnings: suspend (List<Point>, Double?, (WarningQuestion) -> Boolean) -> Warnings? = { line, seconds, asks ->
        orNull {
            val questions = withContext(compute) { warningQuestions(line) }.filter(asks)
            val replies =
                questions.mapNotNull { asked ->
                    val url = asked.url()
                    told.of(url) { service.file(url, ofWarnings = true).bytes }?.let { WarningReply(asked, it) }
                }
            if (questions.isEmpty()) {
                null
            } else {
                withContext(compute) { warningsAlong(replies, line, nowMs() / MS_PER_SECOND, seconds) }.also { found ->
                    found.unread.forEach { at -> replies.getOrNull(at.toInt())?.let { told.forget(it.question.url()) } }
                }
            }
        }
    }
    return RouteWeather(
        forecast = { line, seconds ->
            orNull {
                val request = withContext(compute) { weatherRequest(line) }
                forecasts.of(request) { service.forecast(request).bytes }?.let {
                    forecasts.unlessUnread(request) {
                        withContext(compute) { weatherAlong(it.direct(), line, nowMs() / MS_PER_SECOND, seconds) }
                    }
                }
            }
        },
        warnings = { line, seconds -> warnings(line, seconds) { true } },
        openWarnings = { line, seconds -> warnings(line, seconds) { it.place == null } },
    )
}

/** Where a service answers this. Only the one asked about a place learns one, a rough one. */
internal fun WarningQuestion.url(): String =
    when (source) {
        WarningSource.NWS -> BuildConfig.WARNINGS_NWS_URL + place.orEmpty()
        WarningSource.INMET -> BuildConfig.WARNINGS_INMET_URL
    }

private suspend fun <T : Any> orNull(ask: suspend () -> T?): T? =
    try {
        ask()
    } catch (e: CoreException) {
        Log.w(TAG, "The weather of a route is not known (${e.javaClass.simpleName})")
        null
    }

/** What [read] makes of the answer to [question], which is not kept when it cannot. */
private suspend fun <T> Remembered.unlessUnread(
    question: String,
    read: suspend () -> T,
): T =
    try {
        read()
    } catch (e: CoreException) {
        forget(question)
        throw e
    }
