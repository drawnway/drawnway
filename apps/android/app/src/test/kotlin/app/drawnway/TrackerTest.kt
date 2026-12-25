package app.drawnway

import app.drawnway.core.Point
import app.drawnway.nav.TrackerService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val SERVER = "https://tracker.example/"
private const val TOKEN = "not-a-real-token"

class TrackerTest {
    private val asked = mutableListOf<Request>()
    private var code = 200
    private var meanwhile: () -> Unit = {}

    /** Answers on the spot, so no request leaves the test. */
    private val answering =
        Interceptor { chain ->
            asked += chain.request()
            meanwhile()
            Response
                .Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("")
                .body("[]".toResponseBody("application/json".toMediaType()))
                .build()
        }

    private val values = mutableMapOf<String, String>()
    private val disk =
        object : TrackerDisk {
            override fun read(key: String): String? = values[key]

            override fun write(values: Map<String, String>) {
                this@TrackerTest.values.putAll(values)
            }

            override fun clear() = this@TrackerTest.values.clear()
        }

    private var keystoreWorks = true
    private var keys = 0

    /** Stands in for the Keystore, which a JVM does not have. It only reverses the bytes. */
    private val box =
        object : SecretBox {
            override fun seal(plain: ByteArray): ByteArray? {
                if (!keystoreWorks) return null
                keys = 1
                return plain.reversedArray()
            }

            override fun open(sealed: ByteArray): ByteArray? = sealed.reversedArray().takeIf { keystoreWorks }

            override fun destroy() {
                keys = 0
            }
        }

    private val device = TrackerDevice(3, "Car")
    private val seen = Sighting(Point(48.8584, 2.2945), seenAtMs = 1_000)
    private var devices: List<TrackerDevice>? = listOf(device)
    private var positions: List<Sighting>? = listOf(seen)

    private val state = MutableStateFlow(UiState())
    private val tracker = newTracker(state)

    private fun newTracker(into: MutableStateFlow<UiState>) =
        Tracker(
            state = into,
            scope = CoroutineScope(Dispatchers.Unconfined),
            vault = TrackerVault(disk, box),
            service = TrackerService("Drawnway/test", Dispatchers.Unconfined, OkHttpClient.Builder().addInterceptor(answering).build()),
            reader = TrackerReader(devices = { devices }, position = { positions }),
            lane = Dispatchers.Unconfined,
        )

    private val shown get() = state.value.tracker

    private fun setUp() {
        tracker.actions.check("tracker.example", TOKEN)
        tracker.actions.pick(device)
        asked.clear()
    }

    @Test
    fun aCheckAsksForTheDevicesWithTheToken() {
        tracker.actions.check("tracker.example", TOKEN)
        assertEquals("${SERVER}api/devices", asked.single().url.toString())
        assertEquals("Bearer $TOKEN", asked.single().header("Authorization"))
        assertEquals(listOf(device), shown.devices)
        assertEquals(SERVER, shown.server)
        assertFalse(shown.busy)
        assertFalse("the token is not kept as typed", values.values.any { TOKEN in it })
    }

    @Test
    fun nothingIsSentToAnAddressWithoutHttps() {
        tracker.actions.check("http://tracker.example", TOKEN)
        assertEquals(TrackerProblem.BadAddress, shown.problem)
        assertTrue(asked.isEmpty())
        assertTrue(values.isEmpty())
    }

    @Test
    fun locatingAsksOnceForTheLastPosition() {
        setUp()
        tracker.actions.locate()
        assertEquals("${SERVER}api/positions?deviceId=3", asked.single().url.toString())
        assertEquals(seen, shown.car)
        assertNull(shown.problem)
    }

    @Test
    fun aPositionThatComesAfterAnotherVehicleIsPickedIsNotShownAsIts() {
        setUp()
        val other = TrackerDevice(4, "Van")
        meanwhile = { tracker.actions.pick(other) }
        tracker.actions.locate()
        assertEquals(other, shown.device)
        assertNull(shown.car)
        assertFalse(shown.busy)
    }

    @Test
    fun eachWayOfGettingNothingIsTold() {
        setUp()
        for ((answered, problem) in mapOf(401 to TrackerProblem.TokenRefused, 500 to TrackerProblem.BadAnswer)) {
            code = answered
            tracker.actions.locate()
            assertEquals(problem, shown.problem)
        }
        code = 200
        positions = emptyList()
        tracker.actions.locate()
        assertEquals(TrackerProblem.NoPosition, shown.problem)
        positions = null
        tracker.actions.locate()
        assertEquals(TrackerProblem.BadAnswer, shown.problem)
        keystoreWorks = false
        tracker.actions.locate()
        assertEquals(TrackerProblem.Storage, shown.problem)
    }

    @Test
    fun aRefusedTokenIsNotKept() {
        code = 401
        tracker.actions.check(SERVER, TOKEN)
        assertEquals(TrackerProblem.TokenRefused, shown.problem)
        assertTrue(values.isEmpty())
    }

    @Test
    fun aDeviceThatCannotEncryptKeepsNothing() {
        keystoreWorks = false
        tracker.actions.check(SERVER, TOKEN)
        assertEquals(TrackerState(problem = TrackerProblem.Storage), shown)
        assertTrue(values.isEmpty())
    }

    @Test
    fun theSetupIsThereAfterARestart() {
        setUp()
        val later = MutableStateFlow(UiState())
        newTracker(later).load()
        assertEquals(TrackerState(server = SERVER, device = device), later.value.tracker)
    }

    @Test
    fun forgettingWipesEverything() {
        setUp()
        tracker.actions.locate()
        tracker.actions.forget()
        assertEquals(TrackerState(), shown)
        assertTrue(values.isEmpty())
        assertEquals(0, keys)
    }

    @Test
    fun theOnlyDeviceOfAnAccountIsTheVehicle() {
        tracker.actions.check(SERVER, TOKEN)
        assertTrue(shown.ready)
        assertEquals(device, shown.device)
    }

    @Test
    fun withSeveralDevicesTheDriverPicksAlsoAfterARestart() {
        devices = listOf(device, TrackerDevice(4, "Van"))
        tracker.actions.check(SERVER, TOKEN)
        assertNull(shown.device)

        val later = MutableStateFlow(UiState())
        val again = newTracker(later).apply { load() }
        assertEquals("the server can still be forgotten", SERVER, later.value.tracker.server)
        again.actions.list()

        assertEquals(devices, later.value.tracker.devices)
    }

    @Test
    fun whereTheVehicleWasIsThereAfterARestartAndGoneOncePutAway() {
        setUp()
        tracker.actions.locate()
        val later = MutableStateFlow(UiState())
        newTracker(later).load()
        assertEquals(seen, later.value.tracker.car)

        tracker.actions.dismiss()
        newTracker(later).load()
        assertNull(later.value.tracker.car)
    }

    @Test
    fun aVehicleOnScreenIsFollowedAndAFailureLeavesItWhereItWas() {
        setUp()
        tracker.actions.refresh()
        assertTrue("nothing is asked before the driver asks", asked.isEmpty())
        tracker.actions.locate()

        val moved = Sighting(Point(48.8600, 2.3000), seenAtMs = 2_000)
        positions = listOf(moved)
        tracker.actions.refresh()
        assertEquals(moved, shown.car)

        code = 500
        tracker.actions.refresh()
        assertEquals(moved, shown.car)
        assertNull(shown.problem)
    }
}
