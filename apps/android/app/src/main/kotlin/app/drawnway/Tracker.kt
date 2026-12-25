package app.drawnway

import android.content.Context
import app.drawnway.core.CoreException
import app.drawnway.core.trackedDevices
import app.drawnway.core.trackedPosition
import app.drawnway.nav.TrackerReply
import app.drawnway.nav.TrackerService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl

/** What the screen can ask of the driver's tracker. */
class TrackerActions(
    /** Tries an address and a token, and lists the devices when they pass. */
    val check: (String, String) -> Unit,
    /** Lists the devices again, with the address and the token kept. */
    val list: () -> Unit,
    val pick: (TrackerDevice) -> Unit,
    val locate: () -> Unit,
    /** Looks for the vehicle again while it is on screen, and says nothing when that fails. */
    val refresh: () -> Unit,
    /** Wipes the address, the token and everything read with them. */
    val forget: () -> Unit,
    /** Takes the vehicle off the map. */
    val dismiss: () -> Unit,
)

/** Reads the answers of the server. Each gives null for one that cannot be read. */
internal class TrackerReader(
    val devices: (ByteArray) -> List<TrackerDevice>?,
    /** An empty list when the server has no position yet. */
    val position: (ByteArray) -> List<Sighting>?,
)

/** The reader of the core. */
private val coreReader =
    TrackerReader(
        devices = { bytes ->
            try {
                trackedDevices(bytes.direct()).map { TrackerDevice(it.id, it.name) }
            } catch (_: CoreException) {
                null
            }
        },
        position = { bytes ->
            try {
                listOfNotNull(trackedPosition(bytes.direct())).map { Sighting(it.point, it.fixTimeMs, it.speedKph) }
            } catch (_: CoreException) {
                null
            }
        },
    )

/**
 * The driver's own tracker server. It is asked when the driver asks and while the vehicle found is
 * on screen, one request at a time. The calls come from the main thread.
 */
internal class Tracker(
    private val state: MutableStateFlow<UiState>,
    private val scope: CoroutineScope,
    private val vault: TrackerVault,
    private val service: TrackerService,
    private val reader: TrackerReader,
    /** One lane for the vault, so that forgetting always comes after a save already under way. */
    private val lane: CoroutineDispatcher,
) {
    private var job: Job? = null

    val actions = TrackerActions(::check, ::listAgain, ::pick, ::locate, ::refresh, ::forget, ::dismiss)

    fun load() = change { vault.setup() }

    private fun check(
        address: String,
        token: String,
    ) {
        val server = trackerAddress(address)
        val secret = trackerToken(token)
        when {
            server == null -> change { failed(TrackerProblem.BadAddress) }
            secret == null -> change { failed(TrackerProblem.BadToken) }
            else -> ask { list(server, secret) }
        }
    }

    private suspend fun list(
        server: HttpUrl,
        token: String,
    ) {
        when (val reply = service.devices(server, token)) {
            is TrackerReply.Failed -> {
                change { failed(reply.problem) }
            }

            is TrackerReply.Answer -> {
                val devices = withContext(lane) { reader.devices(reply.bytes) }
                when {
                    devices == null -> change { failed(TrackerProblem.BadAnswer) }
                    devices.isEmpty() -> change { failed(TrackerProblem.NoDevices) }
                    else -> keep(server.toString(), token, devices)
                }
            }
        }
    }

    private suspend fun keep(
        server: String,
        token: String,
        devices: List<TrackerDevice>,
    ) {
        if (withContext(lane) { vault.save(server, token) }) {
            change { listed(server, devices) }
            // With one there is nothing to choose.
            devices.singleOrNull()?.let(::pick)
        } else {
            change { TrackerState(problem = TrackerProblem.Storage) }
        }
    }

    private fun listAgain() {
        val server =
            state.value.tracker.server
                ?.let(::trackerAddress) ?: return
        ask {
            val token = withContext(lane) { vault.token() }
            if (token == null) change { failed(TrackerProblem.Storage) } else list(server, token)
        }
    }

    private fun refresh() {
        val shown = state.value.tracker
        val server = shown.server?.let(::trackerAddress)
        val device = shown.device
        val idle = shown.car != null && job?.isActive != true
        if (server == null || device == null || !idle) return
        job =
            scope.launch {
                val reply = withContext(lane) { vault.token() }?.let { service.position(server, it, device.id) }
                val car = (reply as? TrackerReply.Answer)?.let { withContext(lane) { reader.position(it.bytes) } }?.firstOrNull()
                // It may have been put away, or another device picked, in the meantime.
                if (car != null && state.value.tracker.let { it.car != null && it.device == device }) see(car)
            }
    }

    private fun see(car: Sighting) {
        vault.seen(car)
        change { saw(car) }
    }

    private fun pick(device: TrackerDevice) {
        vault.pick(device)
        change { picked(device) }
    }

    private fun locate() {
        val setup = state.value.tracker
        val server = setup.server?.let(::trackerAddress) ?: return
        val device = setup.device ?: return
        ask {
            val token = withContext(lane) { vault.token() }
            if (token == null) {
                change { failed(TrackerProblem.Storage) }
            } else {
                find(server, token, device.id)
            }
        }
    }

    private suspend fun find(
        server: HttpUrl,
        token: String,
        deviceId: Long,
    ) {
        val reply = service.position(server, token, deviceId)
        val found = (reply as? TrackerReply.Answer)?.let { withContext(lane) { reader.position(it.bytes) } }
        val car = found?.firstOrNull()
        when {
            // Another vehicle was picked meanwhile: this is not where that one is.
            state.value.tracker.device
                ?.id != deviceId -> change { copy(busy = false) }

            reply is TrackerReply.Failed -> change { failed(reply.problem) }

            found == null -> change { failed(TrackerProblem.BadAnswer) }

            car == null -> change { failed(TrackerProblem.NoPosition) }

            else -> see(car)
        }
    }

    private fun forget() {
        job?.cancel()
        change { TrackerState() }
        scope.launch(lane) { vault.forget() }
    }

    private fun dismiss() {
        vault.seen(null)
        change { dismissed() }
    }

    /** One request at a time: a second tap while one is out does nothing. */
    private fun ask(request: suspend () -> Unit) {
        if (state.value.tracker.busy) return
        change { asking() }
        job = scope.launch { request() }
    }

    private fun change(next: TrackerState.() -> TrackerState) = state.update { it.copy(tracker = it.tracker.next()) }
}

/** The tracker of the app, with what was set up before already on screen. */
internal fun trackerFor(
    context: Context,
    state: MutableStateFlow<UiState>,
    scope: CoroutineScope,
    io: CoroutineDispatcher,
): Tracker =
    Tracker(
        state = state,
        scope = scope,
        vault = TrackerVault(PreferencesDisk(context), KeystoreBox()),
        service = TrackerService(agent = "Drawnway/${BuildConfig.VERSION_NAME} (${BuildConfig.APPLICATION_ID})", io = io),
        reader = coreReader,
        lane = io.limitedParallelism(1),
    ).apply { load() }
