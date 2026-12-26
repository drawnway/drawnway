package app.drawnway.nav

import app.drawnway.core.Point
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadServiceTest {
    private var now = 1_000_000L
    private val asked = mutableListOf<Request>()
    private var code = 200
    private var body = "{}"

    /** What a host answers when it is not [body]. */
    private val bodies = mutableMapOf<String, String>()

    /** Answers on the spot, so no request leaves the test. */
    private val answering =
        Interceptor { chain ->
            asked += chain.request()
            val body = bodies[chain.request().url.host] ?: body
            Response
                .Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }

    private val service =
        RoadService(
            searchUrl = "https://search.invalid/api/",
            routeUrl = "https://route.invalid/route",
            pointsUrls = listOf("https://points.invalid/api", "https://spare.invalid/api"),
            agent = "Drawnway/test",
            io = Dispatchers.Unconfined,
            clock = { now },
            client = OkHttpClient.Builder().addInterceptor(answering).build(),
        )

    private val masp = Point(-23.561414, -46.655881)

    /** The core writes these. Here any body does. */
    private val request = """{"costing":"auto"}"""

    @Test
    fun theSearchSaysWhoAsksAndOnlyRoughlyWhere() =
        runTest {
            val answer = service.places("Parque Ibirapuera", masp, "pt-BR")
            assertArrayEquals("{}".toByteArray(), answer.bytes)
            val url = asked.single().url
            assertEquals("Parque Ibirapuera", url.queryParameter("q"))
            assertEquals("default", url.queryParameter("lang"))
            assertEquals("-23.56", url.queryParameter("lat"))
            assertEquals("-46.66", url.queryParameter("lon"))
            assertEquals("0.1", url.queryParameter("location_bias_scale"))
            assertEquals("Drawnway/test", asked.single().header("User-Agent"))
        }

    @Test
    fun onlyTheLanguagesTheSearchKnowsAreAskedFor() {
        assertEquals("en", searchLanguage("en-US"))
        assertEquals("fr", searchLanguage("fr"))
        assertEquals("default", searchLanguage("zh-CN"))
        assertEquals("default", searchLanguage("es"))
    }

    @Test
    fun theRouteRequestIsSentAsItWasWritten() =
        runTest {
            service.route(request)
            val sent = Buffer().also { asked.single().body!!.writeTo(it) }.readUtf8()
            assertEquals(request, sent)
            assertEquals("Drawnway/test", asked.single().header("X-Client-Id"))
        }

    @Test
    fun thePlacesOfAForecastGoInTheBodyAndNotInTheAddress() =
        runTest {
            service.forecast("latitude=-23.6&longitude=-46.7")
            val sent = asked.single()
            assertEquals(null, sent.url.query)
            assertEquals("application/x-www-form-urlencoded; charset=utf-8", sent.body!!.contentType().toString())
            assertEquals("latitude=-23.6&longitude=-46.7", Buffer().also { sent.body!!.writeTo(it) }.readUtf8())
        }

    @Test
    fun aServiceThatRefusesIsLeftAloneForAWhile() =
        runTest {
            code = 429
            assertEquals(RoadProblem.Refused, service.places("a", null, "en").problem)
            code = 200
            assertEquals(RoadProblem.Refused, service.places("a", null, "en").problem)
            assertEquals(1, asked.size)
            now += 61_000
            assertNull(service.places("a", null, "en").problem)
            assertEquals(2, asked.size)
        }

    @Test
    fun aServiceThatRefusesDoesNotHoldTheOthersBack() =
        runTest {
            code = 429
            assertEquals(RoadProblem.Refused, service.places("a", null, "en").problem)
            code = 200
            assertNull(service.route(request).problem)
            assertNull(service.beside("query").problem)
        }

    @Test
    fun aMapServiceThatRefusesTakesATapSecondsLater() =
        runTest {
            code = 429
            assertEquals(RoadProblem.Unreachable, service.beside("query", byTap = true).problem)
            code = 200
            now += 5_000
            assertEquals(RoadProblem.Unreachable, service.beside("query", byTap = true).problem)
            now += 6_000
            assertNull(service.beside("query", byTap = true).problem)
        }

    @Test
    fun carParksAreSearchedForAroundAPlace() =
        runTest {
            service.placeAt(Point(48.85837, 2.29448), "en", parking = true)
            val url = asked.single().url
            assertEquals("/reverse", url.encodedPath)
            assertEquals(listOf("amenity:parking", "0.5"), listOf(url.queryParameter("osm_tag"), url.queryParameter("radius")))
        }

    @Test
    fun aWeatherAgencyThatRefusesDoesNotHoldTheFilesOfTheRoadBack() =
        runTest {
            code = 429
            assertEquals(RoadProblem.Refused, service.file("https://agency.example/alerts", ofWarnings = true).problem)
            code = 200
            assertNull(service.file("https://data.example/cameras.json").problem)
        }

    @Test
    fun noPathIsToldApartFromOtherErrorsOfTheRouter() =
        runTest {
            code = 400
            body = """{"error_code":442,"error":"No path could be found for input"}"""
            assertEquals(RoadProblem.NoWay, service.route(request).problem)
            body = """{"error_code":171}"""
            now += 2_000
            assertEquals(RoadProblem.NoRoad, service.route(request).problem)
            body = """{"error_code":154}"""
            now += 2_000
            assertEquals(RoadProblem.TooFar, service.route(request).problem)
            body = """{"error_code":199}"""
            now += 2_000
            assertEquals(RoadProblem.Nothing, service.route(request).problem)
        }

    @Test
    fun anAnswerThatIsAnErrorOrTooLargeIsNothing() =
        runTest {
            code = 400
            assertEquals(RoadProblem.Nothing, service.route(request).problem)
            code = 200
            body = "x".repeat(4 * 1024 * 1024 + 1)
            now += 2_000
            assertEquals(RoadProblem.Nothing, service.route(request).problem)
        }

    @Test
    fun aMapServiceThatIsDownIsRestedAndTheSpareOneIsAsked() =
        runTest {
            // Down, and saying so in a page sent as a good answer.
            bodies["points.invalid"] = "<html>runtime error</html>"
            assertNull(service.beside("query").problem)
            assertEquals(listOf("points.invalid", "spare.invalid"), asked.map { it.url.host })

            // While it rests, only the spare one is asked.
            asked.clear()
            now += 60_000
            assertNull(service.beside("query").problem)
            assertEquals(listOf("spare.invalid"), asked.map { it.url.host })

            // Rested, it is tried again, and once it answers it is the first one asked as before.
            asked.clear()
            bodies.clear()
            now += 5 * 60_000
            assertNull(service.beside("query").problem)
            assertEquals(listOf("points.invalid"), asked.map { it.url.host })
        }

    @Test
    fun aTapAsksAgainAtOnceWithTheServicesResting() =
        runTest {
            bodies["points.invalid"] = "down"
            bodies["spare.invalid"] = "down"
            assertEquals(RoadProblem.Unreachable, service.beside("query").problem)

            // The network is back, and the driver taps "Try again".
            bodies.clear()
            asked.clear()
            now += 2_000
            assertNull(service.beside("query", byTap = true).problem)
            assertEquals(listOf("points.invalid"), asked.map { it.url.host })
        }

    @Test
    fun thoseWhoWaitedForAMapServiceThatFailedDoNotTryItAgain() =
        runTest {
            // Asked just now, so the next one waits a moment, and the others wait for it.
            service.beside("query")
            asked.clear()
            bodies["points.invalid"] = "down"
            val answers = List(3) { async { service.beside("query") } }.awaitAll()
            assertTrue(answers.all { it.problem == null })
            assertEquals(1, asked.count { it.url.host == "points.invalid" })
        }

    @Test
    fun withEveryMapServiceDownThereIsNoAnswerAndNoneIsAskedAgainAtOnce() =
        runTest {
            body = "down"
            assertEquals(RoadProblem.Unreachable, service.beside("query").problem)
            assertEquals(RoadProblem.Unreachable, service.beside("query").problem)
            assertEquals(2, asked.size)
        }
}
