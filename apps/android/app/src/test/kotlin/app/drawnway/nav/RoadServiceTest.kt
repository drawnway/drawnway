package app.drawnway.nav

import app.drawnway.core.Point
import kotlinx.coroutines.Dispatchers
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
    private val park = Point(-23.587416, -46.657634)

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
    fun theRouteIsAskedFromOnePointToTheOther() =
        runTest {
            service.route(masp, park)
            val sent = Buffer().also { asked.single().body!!.writeTo(it) }.readUtf8()
            assertEquals(routeRequest(masp, park), sent)
            assertTrue(sent.contains("""{"lat":-23.561414,"lon":-46.655881},{"lat":-23.587416,"lon":-46.657634}"""))
            assertEquals("Drawnway/test", asked.single().header("X-Client-Id"))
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
            assertNull(service.route(masp, park).problem)
            assertNull(service.beside("query").problem)
        }

    @Test
    fun anAnswerThatIsAnErrorOrTooLargeIsNothing() =
        runTest {
            code = 400
            assertEquals(RoadProblem.Nothing, service.route(masp, park).problem)
            code = 200
            body = "x".repeat(4 * 1024 * 1024 + 1)
            now += 2_000
            assertEquals(RoadProblem.Nothing, service.route(masp, park).problem)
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
    fun withEveryMapServiceDownThereIsNoAnswerAndNoneIsAskedAgainAtOnce() =
        runTest {
            body = "down"
            assertEquals(RoadProblem.Unreachable, service.beside("query").problem)
            assertEquals(RoadProblem.Unreachable, service.beside("query").problem)
            assertEquals(2, asked.size)
        }
}
