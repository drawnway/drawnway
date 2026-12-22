package app.drawnway.nav

import app.drawnway.core.Point
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/** The services ask for no more than a request a second. */
private const val BETWEEN_REQUESTS_MS = 1_100L

/** After a service refuses the app, it is left alone for this long. */
private const val REFUSED_FOR_MS = 60_000L
private const val TIMEOUT_S = 12L

/** An answer larger than this is not a list of places or a route. */
private const val MAX_ANSWER_BYTES = 4L * 1024 * 1024
private const val PLACES_ASKED = 8
private const val HTTP_FORBIDDEN = 403
private const val HTTP_TOO_MANY = 429

/** The languages the place search answers in. Any other gets the names as they are written locally. */
private val SEARCH_LANGUAGES = setOf("en", "de", "fr")

/** Why a service gave nothing. */
enum class RoadProblem {
    /** No network, or the service did not answer. */
    Unreachable,

    /** The service refused the app, or was asked too often. It is left alone for a while. */
    Refused,

    /** It answered, with nothing that can be used: no route between the two places. */
    Nothing,
}

internal class RoadAnswer(
    val bytes: ByteArray? = null,
    val problem: RoadProblem? = null,
)

/** The language to ask the place search for, from the tag of the app's language. */
internal fun searchLanguage(languageTag: String): String =
    Locale.forLanguageTag(languageTag).language.takeIf { it in SEARCH_LANGUAGES } ?: "default"

/** What the route service is asked: a car from one point to another, nothing spoken. */
internal fun routeRequest(
    from: Point,
    to: Point,
): String {
    val place = { point: Point -> String.format(Locale.ROOT, """{"lat":%.6f,"lon":%.6f}""", point.lat, point.lng) }
    return """{"locations":[${place(from)},${place(to)}],"costing":"auto","directions_type":"none","units":"kilometers"}"""
}

/**
 * Asks the free public services for places and for a road route. They are shared by everyone
 * and promise nothing, so this asks one thing at a time, never more than once a second, only
 * when the driver asked, and stays away for a while after a refusal.
 */
internal class RoadService(
    private val searchUrl: String,
    private val routeUrl: String,
    /** Says which app is asking, as the services require. */
    private val agent: String,
    private val io: CoroutineDispatcher,
    private val clock: () -> Long,
    private val client: Call.Factory =
        OkHttpClient
            .Builder()
            .callTimeout(TIMEOUT_S, TimeUnit.SECONDS)
            .build(),
) {
    private val gate = Mutex()
    private var lastAt = 0L
    private var refusedUntil = 0L

    suspend fun places(
        text: String,
        near: Point?,
        languageTag: String,
    ): RoadAnswer {
        val url =
            searchUrl
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("q", text)
                .addQueryParameter("limit", PLACES_ASKED.toString())
                .addQueryParameter("lang", searchLanguage(languageTag))
        if (near != null) {
            // Rounded: the service needs the region to rank by, not where the driver stands.
            url.addQueryParameter("lat", String.format(Locale.ROOT, "%.2f", near.lat))
            url.addQueryParameter("lon", String.format(Locale.ROOT, "%.2f", near.lng))
        }
        return ask(Request.Builder().url(url.build()))
    }

    suspend fun route(
        from: Point,
        to: Point,
    ): RoadAnswer {
        val body = routeRequest(from, to).toRequestBody("application/json".toMediaType())
        return ask(
            Request
                .Builder()
                .url(routeUrl)
                .post(body)
                .header("X-Client-Id", agent),
        )
    }

    private suspend fun ask(request: Request.Builder): RoadAnswer =
        gate.withLock {
            if (clock() < refusedUntil) return@withLock RoadAnswer(problem = RoadProblem.Refused)
            val wait = lastAt + BETWEEN_REQUESTS_MS - clock()
            if (wait > 0) delay(wait)
            lastAt = clock()
            try {
                runInterruptible(io) { send(request.header("User-Agent", agent).build()) }
            } catch (_: IOException) {
                RoadAnswer(problem = RoadProblem.Unreachable)
            }
        }

    private fun send(request: Request): RoadAnswer =
        client.newCall(request).execute().use { response ->
            when {
                response.code == HTTP_FORBIDDEN || response.code == HTTP_TOO_MANY -> {
                    refusedUntil = clock() + REFUSED_FOR_MS
                    RoadAnswer(problem = RoadProblem.Refused)
                }

                !response.isSuccessful -> {
                    RoadAnswer(problem = RoadProblem.Nothing)
                }

                else -> {
                    val source = response.body?.source()
                    // One byte more than allowed is asked for, to tell a large answer from a full one.
                    val small = source != null && !source.request(MAX_ANSWER_BYTES + 1)
                    if (source != null && small) RoadAnswer(source.readByteArray()) else RoadAnswer(problem = RoadProblem.Nothing)
                }
            }
        }
}
