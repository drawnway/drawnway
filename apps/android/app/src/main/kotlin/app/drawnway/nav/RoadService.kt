package app.drawnway.nav

import app.drawnway.BuildConfig
import app.drawnway.core.Point
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/** The services ask for no more than a request a second. */
private const val BETWEEN_REQUESTS_MS = 1_100L

/** After a service refuses the app, it is left alone for this long. */
private const val REFUSED_FOR_MS = 60_000L

/** A map service refuses a second request that comes too soon, and takes the next one a few seconds later. */
private const val POINTS_REFUSED_FOR_MS = 10_000L
private const val TIMEOUT_S = 12L

/** What stands beside a whole route takes the map service longer, and nobody waits on it. */
private const val BESIDE_TIMEOUT_S = 40L

/** A map service that failed is rested this long, and twice as long after each failure in a row. */
private const val REST_MS = 5 * 60_000L
private const val LONGEST_REST_DOUBLINGS = 6

/** An answer larger than this is not a list of places or a route. */
private const val MAX_ANSWER_BYTES = 4L * 1024 * 1024

/** More than are shown: the service gives one park in ten parts, before others that are nearer. */
private const val PLACES_ASKED = 40

/** Some rows are more stretches of a street already listed, so more are asked for than are shown. */
private const val STREETS_ASKED = 20
private const val STRETCHES_ASKED = 50

/** How far from a place car parks are searched for, as the list of a map service does. */
private const val PARKING_KM = "0.5"

/** About 15 km: a street of the same name further away is another one. */
private const val AROUND_DEG = 0.135

/**
 * How much being near counts beside the name. Left to the service, the big avenues around come
 * before a street of the very name asked for, which is then not found at all.
 */
private const val NEARNESS = "0.1"
private const val HTTP_FORBIDDEN = 403
private const val HTTP_TOO_MANY = 429

/** An error of the router says which in its first bytes. */
private const val MAX_ERROR_BYTES = 2L * 1024
private val ERROR_CODE = Regex(""""error_code"\s*:\s*(\d+)""")

/** What the router calls no path between the places, and places it finds no road at. */
private const val NO_PATH = "442"
private const val PAST_THE_LONGEST = "154"
private val NO_ROAD_THERE = setOf("170", "171")

/** The languages the place search answers in. Any other gets the names as they are written locally. */
private val SEARCH_LANGUAGES = setOf("en", "de", "fr")

/** Why a service gave nothing. */
enum class RoadProblem {
    /** No network, or the service did not answer. */
    Unreachable,

    /** The service refused the app, or was asked too often. It is left alone for a while. */
    Refused,

    /** The router found no way between the places, which with places left out means no way around them. */
    NoWay,

    /** The router knows no road at one of the places. */
    NoRoad,

    /** The places are further apart than the service calculates. */
    TooFar,

    /** The way starts, stops or ends inside the zone to go around. */
    InsideZone,

    /** Only the engine on the phone can answer, and no region kept there holds the way. */
    NoRegion,

    /** It answered with another error, or with nothing that can be used. */
    Nothing,
}

internal class RoadAnswer(
    val bytes: ByteArray? = null,
    val problem: RoadProblem? = null,
    /** The stops as the order that was asked for has them. Null when the answer itself says it. */
    val order: List<Int>? = null,
)

/** The language to ask the place search for, from the tag of the app's language. */
internal fun searchLanguage(languageTag: String): String =
    Locale.forLanguageTag(languageTag).language.takeIf { it in SEARCH_LANGUAGES } ?: "default"

/**
 * Asks the free public services for places and for a road route. They are shared by everyone
 * and promise nothing, so this asks one thing at a time, never more than once a second, only
 * when the driver asked, and stays away for a while after a refusal.
 */
private val FORM = "application/x-www-form-urlencoded".toMediaType()

internal class RoadService(
    private val searchUrl: String,
    private val routeUrl: String,
    /** The map services that tell what stands beside a route, the preferred one first. */
    pointsUrls: List<String>,
    /** Says which app is asking, as the services require. */
    private val agent: String,
    private val io: CoroutineDispatcher,
    private val clock: () -> Long,
    private val client: Call.Factory =
        OkHttpClient
            .Builder()
            .callTimeout(TIMEOUT_S, TimeUnit.SECONDS)
            .build(),
    /** Calculates on the device, where a region kept there holds everything asked about. */
    private val phone: PhoneRouter? = null,
) {
    private val search = Lane()
    private val routing = Lane()
    private val points = pointsUrls.map { Lane(it, POINTS_REFUSED_FOR_MS) }
    private val files = Lane()
    private val forecasts = Lane()
    private val warnings = Lane()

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
        return ask(search, Request.Builder().url(url.near(near).build()))
    }

    /** What the map has at a point the driver looks at, or the car parks around it. */
    suspend fun placeAt(
        point: Point,
        languageTag: String,
        parking: Boolean = false,
    ): RoadAnswer {
        val url =
            requireNotNull(searchUrl.toHttpUrl().resolve("/reverse"))
                .newBuilder()
                .addQueryParameter("lat", String.format(Locale.ROOT, "%.5f", point.lat))
                .addQueryParameter("lon", String.format(Locale.ROOT, "%.5f", point.lng))
                .addQueryParameter("lang", searchLanguage(languageTag))
        if (parking) {
            url
                .addQueryParameter("osm_tag", "amenity:parking")
                .addQueryParameter("radius", PARKING_KM)
                .addQueryParameter("limit", PLACES_ASKED.toString())
        }
        return ask(search, Request.Builder().url(url.build()))
    }

    /** Streets by name. Asked for by their local names, which are those the route answer gives. */
    suspend fun streets(
        name: String,
        near: Point?,
    ): RoadAnswer = ask(search, Request.Builder().url(streetUrl(name, STREETS_ASKED).near(near).build()))

    /** Every stretch of one street around a point of it. */
    suspend fun stretches(
        name: String,
        around: Point,
    ): RoadAnswer {
        val corners = listOf(around.lng - AROUND_DEG, around.lat - AROUND_DEG, around.lng + AROUND_DEG, around.lat + AROUND_DEG)
        val url =
            streetUrl(name, STRETCHES_ASKED)
                .near(around)
                .addQueryParameter("dedupe", "0")
                .addQueryParameter("bbox", corners.joinToString(",") { String.format(Locale.ROOT, "%.3f", it) })
        return ask(search, Request.Builder().url(url.build()))
    }

    private fun streetUrl(
        name: String,
        limit: Int,
    ): HttpUrl.Builder =
        searchUrl
            .toHttpUrl()
            .newBuilder()
            .addQueryParameter("q", name)
            .addQueryParameter("limit", limit.toString())
            .addQueryParameter("lang", "default")
            .addQueryParameter("osm_tag", "highway")
            .addQueryParameter("layer", "street")

    /** Rounded: the service needs the region to rank by, not where the driver stands. */
    private fun HttpUrl.Builder.near(point: Point?): HttpUrl.Builder =
        apply {
            if (point != null) {
                addQueryParameter("lat", String.format(Locale.ROOT, "%.2f", point.lat))
                addQueryParameter("lon", String.format(Locale.ROOT, "%.2f", point.lng))
                addQueryParameter("location_bias_scale", NEARNESS)
            }
        }

    /**
     * Calculates a route on the device, or sends the request as the core wrote it. With [bestOrder] the same server also puts
     * the stops in the order that makes the shortest trip.
     */
    suspend fun route(
        request: String,
        bestOrder: Boolean = false,
    ): RoadAnswer = phoneFirst(phone?.route(request, bestOrder)) { routeOnline(request, bestOrder) }

    /** The same, from the regions kept on the device or not at all. */
    suspend fun routeOnDevice(
        request: String,
        bestOrder: Boolean = false,
    ): RoadAnswer = phone?.route(request, bestOrder) ?: RoadAnswer(problem = RoadProblem.NoRegion)

    /**
     * What the device answers is final when it is a route. With no way inside the region there
     * may be one outside it, which only the server knows; when that cannot be reached either,
     * what the device said stands.
     */
    private suspend fun phoneFirst(
        phone: RoadAnswer?,
        online: suspend () -> RoadAnswer,
    ): RoadAnswer {
        if (phone?.bytes != null) return phone
        val answer = online()
        return if (phone != null && answer.problem == RoadProblem.Unreachable) phone else answer
    }

    private suspend fun routeOnline(
        request: String,
        bestOrder: Boolean,
    ): RoadAnswer {
        val body = request.toRequestBody("application/json".toMediaType())
        return ask(
            routing,
            Request
                .Builder()
                .url(if (bestOrder) routeUrl.removeSuffix("/route") + "/optimized_route" else routeUrl)
                .post(body)
                .header("X-Client-Id", agent),
        )
    }

    /**
     * Matches a line to the roads, as the core wrote the request. It is the router's server,
     * so it waits in the same lane, and longer: a long line takes a while.
     */
    suspend fun match(request: String): RoadAnswer = phoneFirst(phone?.match(request)) { askRouter("/trace_attributes", request) }

    /** The same, from the regions kept on the device or not at all. */
    suspend fun matchOnDevice(request: String): RoadAnswer? = phone?.match(request)

    /** Asks the server for what only it knows. */
    internal suspend fun askRouter(
        path: String,
        request: String,
    ): RoadAnswer {
        val body = request.toRequestBody("application/json".toMediaType())
        val url = routeUrl.removeSuffix("/route") + path
        return ask(
            routing,
            Request
                .Builder()
                .url(url)
                .post(body)
                .header("X-Client-Id", agent),
            timeoutS = BESIDE_TIMEOUT_S,
        )
    }

    /**
     * Asks a map service what stands beside a route: one request for the whole of it. A
     * service that fails is rested and the next one is asked, so one that is down neither
     * takes the marks away nor is knocked on at every route opened.
     */
    suspend fun beside(
        query: String,
        timeoutS: Long = BESIDE_TIMEOUT_S,
        /** Asked by a tap: also of a service that failed a moment ago, as the network may be back. */
        byTap: Boolean = false,
    ): RoadAnswer {
        val body = FormBody.Builder().add("data", query).build()
        return points.firstNotNullOfOrNull { lane ->
            askUnlessRested(lane, Request.Builder().url(lane.url).post(body), timeoutS, byTap)
        }
            ?: RoadAnswer(problem = RoadProblem.Unreachable)
    }

    /** Null when the service is rested. Those who waited their turn while it failed do not wait for it again. */
    private suspend fun askUnlessRested(
        lane: Lane,
        request: Request.Builder,
        timeoutS: Long,
        byTap: Boolean,
    ): RoadAnswer? =
        lane.gate.withLock {
            if (!byTap && clock() < lane.restedUntil) return@withLock null
            val answer = send(lane, request, BETWEEN_REQUESTS_MS, timeoutS)
            // A service that is down may say so in a page sent as a good answer.
            if (answer.bytes?.firstOrNull { !it.toInt().toChar().isWhitespace() } == '{'.code.toByte()) {
                lane.failures = 0
                return@withLock answer
            }
            lane.restedUntil = clock() + (REST_MS shl lane.failures.coerceAtMost(LONGEST_REST_DOUBLINGS))
            lane.failures++
            null
        }

    /**
     * Fetches a file of data published for the app. One that does not exist gives nothing:
     * the data may have no points there, or not cover that part of the world at all, and
     * only a map service can tell the two apart.
     */
    suspend fun file(
        url: String,
        /** From a weather agency: when it refuses or is slow, the files of the road do not wait for it. */
        ofWarnings: Boolean = false,
    ): RoadAnswer = ask(if (ofWarnings) warnings else files, Request.Builder().url(url), between = 0)

    /** The forecast for the places of a [form] the core wrote. */
    suspend fun forecast(form: String): RoadAnswer =
        ask(forecasts, Request.Builder().url(BuildConfig.FORECAST_URL).post(form.toRequestBody(FORM)))

    private suspend fun ask(
        lane: Lane,
        request: Request.Builder,
        between: Long = BETWEEN_REQUESTS_MS,
        timeoutS: Long = TIMEOUT_S,
    ): RoadAnswer = lane.gate.withLock { send(lane, request, between, timeoutS) }

    /** Only with the gate of [lane] held. */
    private suspend fun send(
        lane: Lane,
        request: Request.Builder,
        between: Long,
        timeoutS: Long,
    ): RoadAnswer {
        if (clock() < lane.refusedUntil) return RoadAnswer(problem = RoadProblem.Refused)
        val wait = lane.lastAt + between - clock()
        if (wait > 0) delay(wait)
        lane.lastAt = clock()
        val call = client.newCall(request.header("User-Agent", agent).build())
        call.timeout().timeout(timeoutS, TimeUnit.SECONDS)
        return try {
            call.answered(io) { read(lane, it) }
        } catch (_: IOException) {
            RoadAnswer(problem = RoadProblem.Unreachable)
        }
    }

    private fun read(
        lane: Lane,
        response: Response,
    ): RoadAnswer =
        when {
            response.code == HTTP_FORBIDDEN || response.code == HTTP_TOO_MANY -> {
                lane.refusedUntil = clock() + lane.refusedForMs
                RoadAnswer(problem = RoadProblem.Refused)
            }

            !response.isSuccessful -> {
                RoadAnswer(problem = problemOf(response.peekBody(MAX_ERROR_BYTES).string()))
            }

            else -> {
                val source = response.body?.source()
                // One byte more than allowed is asked for, to tell a large answer from a full one.
                val small = source != null && !source.request(MAX_ANSWER_BYTES + 1)
                if (source != null && small) RoadAnswer(source.readByteArray()) else RoadAnswer(problem = RoadProblem.Nothing)
            }
        }
}

private fun problemOf(error: String): RoadProblem = problemOfCode(ERROR_CODE.find(error)?.groupValues?.get(1))

/** How high the ground is along a line, as the core wrote the request. */
internal suspend fun RoadService.heights(request: String): RoadAnswer = askRouter("/height", request)

/** The roads around a place, as the core wrote the request. */
internal suspend fun RoadService.roadsAround(request: String): RoadAnswer = askRouter("/locate", request)

/** What a number the router gives in place of an answer means. */
internal fun problemOfCode(code: String?): RoadProblem =
    when (code) {
        NO_PATH -> RoadProblem.NoWay
        in NO_ROAD_THERE -> RoadProblem.NoRoad
        PAST_THE_LONGEST -> RoadProblem.TooFar
        else -> RoadProblem.Nothing
    }

/**
 * The requests to one service. Each service has its own limit, so a slow answer from one
 * does not hold the others back, and one that refuses the app is the only one left alone.
 */
private class Lane(
    val url: String = "",
    /** How long it is left alone after it refuses the app. */
    val refusedForMs: Long = REFUSED_FOR_MS,
) {
    val gate = Mutex()
    var lastAt = 0L
    var refusedUntil = 0L

    /** How many times in a row it failed, and until when it is left to recover. */
    @Volatile
    var failures = 0

    @Volatile
    var restedUntil = 0L
}

/** The free public services this build asks about places and roads. */
internal fun roadServiceOf(
    io: CoroutineDispatcher,
    clock: () -> ULong,
    phone: PhoneRouter,
) = RoadService(
    BuildConfig.PLACE_SEARCH_URL,
    BuildConfig.ROAD_ROUTE_URL,
    BuildConfig.ROAD_POINTS_URLS.split(','),
    agent = "Drawnway/${BuildConfig.VERSION_NAME} (${BuildConfig.APPLICATION_ID})",
    io = io,
    clock = { clock().toLong() },
    phone = phone,
)
