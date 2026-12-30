package app.drawnway

import android.util.Log
import app.drawnway.core.Core
import app.drawnway.core.CoreException
import app.drawnway.core.NearbyPlace
import app.drawnway.core.Point
import app.drawnway.core.nearbyStillCovers
import app.drawnway.core.parkingPlaces
import app.drawnway.core.parkingQuery
import app.drawnway.core.placesOpen
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.ZoneId
import java.util.Locale

private const val TAG = "Nearby"

/** How long the answer about a route or a destination is good for. */
private const val ANSWER_FRESH_MS = 7L * 24 * 60 * 60 * 1000

/** What a list is asked about: a stretch of the loaded route, or the surroundings of a place. */
internal data class NearbyAsk(
    val target: NearbyTarget,
    /** How far along the route the driver is, in meters. */
    val fromM: Double,
    val destination: Point?,
)

/** What the lists need from outside the core. */
internal class NearbyOutside(
    /** Sends a query to the map service. Null when it gave nothing. */
    val ask: suspend (String) -> ByteArray?,
    /** How much of the route is left to drive, in meters. Null before the first position. */
    val remaining: () -> Double?,
    /** The car parks around a place, from the place search. It knows fewer, and not what they cost. */
    val parking: suspend (Point) -> ByteArray? = { null },
)

/** The core, as far as this needs it. */
internal class NearbyCore(
    /** What to ask a map service. Null when there is nothing to ask about. */
    val query: suspend (NearbyAsk) -> String?,
    /** The places of an answer. Null when it is not one. */
    val read: suspend (ByteArray, NearbyAsk) -> List<NearbyPlace>?,
    /** Whether an answer asked from the first distance serves at the second, on a route of the third. */
    val covers: suspend (Double, Double, Double) -> Boolean,
    /** Which places of an answer are open now, of those whose hours are understood. */
    val open: suspend (ByteArray) -> Map<Point, Boolean> = { emptyMap() },
)

/** A list as it was read, and which of its places are open. */
private class ReadList(
    val places: List<NearbyPlace>,
    val open: Map<Point, Boolean>,
)

/** The core of the session. All of it runs on [on], the thread of the core. */
internal fun nearbyCore(
    core: () -> Core?,
    on: CoroutineDispatcher,
): NearbyCore =
    NearbyCore(
        query = { ask ->
            withContext(on) {
                if (ask.target == NearbyTarget.Destination) {
                    ask.destination?.let(::parkingQuery)
                } else {
                    core()?.nearbyQuery(ask.target.kind, ask.fromM)
                }
            }
        },
        read = { answer, ask -> withContext(on) { readPlaces(core(), answer, ask) } },
        covers = { asked, from, length -> withContext(on) { nearbyStillCovers(asked, from, length) } },
        open = { answer -> withContext(on) { openNow(answer, localWeekTime(System.currentTimeMillis(), ZoneId.systemDefault())) } },
    )

private fun openNow(
    answer: ByteArray,
    now: LocalWeekTime,
): Map<Point, Boolean> =
    try {
        placesOpen(answer.direct(), now.weekday, now.minute).associate { it.position to it.open }
    } catch (_: CoreException) {
        emptyMap()
    }

private fun readPlaces(
    core: Core?,
    answer: ByteArray,
    ask: NearbyAsk,
): List<NearbyPlace>? =
    try {
        if (ask.target == NearbyTarget.Destination) {
            ask.destination?.let { parkingPlaces(answer.direct(), it) }
        } else {
            core?.nearbyPlaces(answer.direct(), ask.target.kind, ask.fromM)
        }
    } catch (_: CoreException) {
        null
    }

/**
 * The places beside the route and the car parks at its end. A map service is asked only when
 * the driver asks, one request at a time, and its answer is kept for a week.
 */
internal class Nearby(
    private val state: MutableStateFlow<UiState>,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val outside: NearbyOutside,
    private val core: NearbyCore,
    private val folder: File,
    private val wallClock: () -> Long,
) {
    private var asking: Job? = null

    /** Waits for a route to open, to look for car parks at its end. */
    private var waiting: Job? = null

    /** Offers the categories. */
    fun show() {
        val route = state.value.route ?: return
        stop()
        state.update { it.copy(nearby = NearbyState(route, open = true)) }
    }

    fun close() {
        stop()
        state.update { it.copy(nearby = NearbyState()) }
    }

    private fun stop() {
        asking?.cancel()
        waiting?.cancel()
    }

    /** Shows one place of the list on the map, with the list out of the way. */
    fun focus(place: NearbyPlace) {
        state.update { it.copy(nearby = it.nearby.copy(open = false, focus = place)) }
    }

    /** The car parks at the end of the route that is opening, as soon as it is open. */
    fun parkOnceOpen() {
        waiting?.cancel()
        waiting =
            scope.launch {
                if (state.first { it.phase != Phase.Loading }.phase == Phase.Ready) pick(NearbyTarget.Destination)
            }
    }

    fun pick(wanted: NearbyTarget) {
        val route = state.value.route ?: return
        val target = wanted.on(route)
        val current = state.value.nearby
        if (asking?.isActive == true && current.route?.isStill(route) == true && current.target == target) return
        stop()
        state.update { it.copy(nearby = NearbyState(route, open = true, target = target, asking = true)) }
        asking =
            scope.launch {
                val found = find(route, target)
                state.update {
                    val now = it.nearby
                    if (now.route !== route || now.target != target) return@update it
                    val places = found?.places.orEmpty()
                    it.copy(nearby = now.copy(places = places, openNow = found?.open.orEmpty(), asking = false, failed = found == null))
                }
            }
    }

    /** Null when the list could not be had. Nothing is kept then. */
    private suspend fun find(
        route: LoadedRoute,
        target: NearbyTarget,
    ): ReadList? {
        val driving = state.value.phase == Phase.Driving
        val from = outside.remaining()?.takeIf { driving }?.let { (route.lengthMeters - it).coerceAtLeast(0.0) } ?: 0.0
        // The walk counts to the place itself, not to the road by it nor to a car park chosen before.
        val place =
            state.value
                .planNow()
                ?.let { it.hunt?.place ?: it.destination }
                ?.point
        val request = NearbyAsk(target, from, place ?: route.destination())
        val kept = fileOf(route, request)
        return kept?.let { fromDisk(it, route, request) } ?: fromService(kept, request)
    }

    private suspend fun fromDisk(
        file: File,
        route: LoadedRoute,
        request: NearbyAsk,
    ): ReadList? {
        val old = withContext(io) { readKept(file) } ?: return null
        val serves = request.target == NearbyTarget.Destination || core.covers(old.fromM, request.fromM, route.lengthMeters)
        return if (serves) found(old.answer, request) else null
    }

    private suspend fun found(
        answer: ByteArray,
        request: NearbyAsk,
    ): ReadList? = core.read(answer, request)?.let { ReadList(it, core.open(answer)) }

    /** An answer that cannot be read is not kept. */
    private suspend fun fromService(
        kept: File?,
        request: NearbyAsk,
    ): ReadList? {
        val answer = core.query(request)?.let { outside.ask(it) }
        val places = answer?.let { found(it, request) } ?: return searched(request)
        if (kept != null) withContext(io) { write(kept, request.fromM, answer) }
        return places
    }

    /** The car parks when no map service told them. Not kept: the next time the whole list may be had. */
    private suspend fun searched(request: NearbyAsk): ReadList? =
        request.destination
            ?.takeIf { request.target == NearbyTarget.Destination }
            ?.let { outside.parking(it) }
            ?.let { found(it, request) }

    /** Where an answer is kept. Null for a route that is not in the library. */
    private fun fileOf(
        route: LoadedRoute,
        request: NearbyAsk,
    ): File? {
        val name =
            if (request.target == NearbyTarget.Destination) {
                request.destination?.let { String.format(Locale.ROOT, "%.5f,%.5f", it.lat, it.lng) }
            } else {
                route.id?.let { if (route.reversed) "$it-back" else it }
            }
        return name?.let { File(folder, "$it.${request.target.name}") }
    }

    /** An answer on disk: a first line with where it was asked from, then the answer itself. */
    private class Kept(
        val fromM: Double,
        val answer: ByteArray,
    )

    private fun readKept(file: File): Kept? =
        try {
            val fresh = file.isFile && wallClock() - file.lastModified() < ANSWER_FRESH_MS
            if (fresh) keptOf(file.readBytes()) else null
        } catch (e: IOException) {
            Log.w(TAG, "A kept list cannot be read", e)
            null
        }

    private fun keptOf(bytes: ByteArray): Kept? {
        val end = bytes.indexOf('\n'.code.toByte())
        val from = if (end > 0) bytes.decodeToString(0, end).toDoubleOrNull() else null
        return from?.let { Kept(it, bytes.copyOfRange(end + 1, bytes.size)) }
    }

    private fun write(
        file: File,
        fromM: Double,
        answer: ByteArray,
    ) {
        try {
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("no folder for the lists")
            val now = wallClock()
            folder.listFiles()?.filter { now - it.lastModified() >= ANSWER_FRESH_MS }?.forEach { it.delete() }
            file.writeBytes("$fromM\n".encodeToByteArray() + answer)
            file.setLastModified(now)
        } catch (e: IOException) {
            Log.w(TAG, "A list cannot be kept", e)
        }
    }
}

internal fun nearbyOf(
    state: MutableStateFlow<UiState>,
    scope: CoroutineScope,
    dispatchers: DriveDispatchers,
    outside: NearbyOutside,
    core: () -> Core?,
    files: File,
    wallClock: () -> Long,
) = Nearby(
    state,
    scope,
    dispatchers.io,
    outside = outside,
    core = nearbyCore(core, dispatchers.core).fittingCar({ state.value.preferences.electricCar }),
    folder = File(files, "nearby"),
    wallClock = wallClock,
)
