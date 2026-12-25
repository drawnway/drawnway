package app.drawnway

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import app.drawnway.core.MapArea
import app.drawnway.core.areaTiles
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.Interceptor
import org.maplibre.android.MapLibre
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionError
import org.maplibre.android.offline.OfflineRegionStatus
import org.maplibre.android.offline.OfflineTilePyramidRegionDefinition

private const val TAG = "OfflineMaps"

/**
 * What one download may take from the public map server, by its terms of use: a bounded number
 * of tiles and of bytes, and each download started by the person using the app.
 */
internal const val MAX_TILES_PER_DOWNLOAD = 3_000L
private const val MAX_BYTES_PER_DOWNLOAD = 50L * 1024 * 1024

/**
 * A download is stopped this far before the limit, by what the map library says it brought. It
 * says so after the fact, so this alone is no promise. The limit itself is held by
 * [DownloadBudget], which stops the app reading from the network at that byte.
 */
private const val BYTES_ON_THEIR_WAY = 10L * 1024 * 1024

/**
 * A part of a route's map is cut far smaller than the tile limit. In a dense city the byte
 * limit comes first: 35 tiles of central São Paulo measured 11 MB, which puts a part of this
 * size near 31 MB there. One measurement is not a bound, so a part that proves heavier is
 * stopped and passed over.
 */
internal const val MAX_TILES_PER_ROUTE_PART = 100L

/** A pause after each download, so taps in a row do not reach the server as one long run. */
internal const val DOWNLOAD_GAP_MS = 30_000L

/** The map server has tiles down to this zoom. Closer views are drawn from them. */
internal const val MIN_ZOOM = 0
internal const val MAX_ZOOM = 14

internal const val MAX_MAP_NAME = 80

/** A style inside the app, which a download cannot read from where it is. */
private const val ASSET = "asset://"
private const val STYLE_KEPT_S = 10L * 365 * 24 * 3600
private const val MS_PER_S = 1_000L

/** A download that brought nothing for this long is given up, with a message. */
private const val STALL_MS = 45_000L

private const val STORE = "offline_maps"
private const val LAST_ENDED = "last_ended"
private const val NEVER = -1L

/**
 * Whether a download may start at [nowMs]: one at a time, and not right after another. The map
 * server is free and shared, and an app that asks too much of it gets everyone using it refused.
 * A last download that seems to lie ahead means the clock was set back, and holds nothing up.
 */
internal fun mayDownload(
    running: Boolean,
    nowMs: Long,
    lastEndedMs: Long?,
): Boolean = !running && (lastEndedMs == null || nowMs - lastEndedMs !in 0 until DOWNLOAD_GAP_MS)

/** The share of a download that is done, or null while the server has not said how much there is. */
internal fun downloadShare(
    done: Long,
    required: Long,
): Float? = if (required > 0) (done.toFloat() / required).coerceIn(0f, 1f) else null

/** Says why nothing started. The download that is running, if any, goes on. */
private fun MutableStateFlow<UiState>.refuse() = update { it.copy(problem = Problem.MapWait) }

/** What one tap asked for: its parts are made one after another, under one allowance. */
internal class Batch(
    val marks: List<KeptMark>,
    /** Parts of a route's map, which nobody can zoom in on to make smaller. */
    val ofRoute: Boolean,
) {
    var index = 0

    val mark: KeptMark
        get() = marks[index]
}

/** The one place there is for a download, and which try holds it. */
internal class DownloadPlace {
    /** One try at a download. A later one for the same route is another claim. */
    class Claim

    private var holder: Claim? = null

    val taken: Boolean
        get() = holder != null

    fun take(): Claim = Claim().also { holder = it }

    fun leave() {
        holder = null
    }

    fun isHeldBy(claim: Claim): Boolean = holder === claim
}

/**
 * Keeps parts of the map on the device, so a route still has its streets with no network. The
 * map library does the download and the storage. This class starts one download at a time and
 * holds it to the limits of the map server: all that one tap asked for counts as one download.
 *
 * Used from the main thread only, which is also where the map library answers.
 */
internal class OfflineMaps(
    context: Context,
    private val state: MutableStateFlow<UiState>,
    /** The map style: an address, or one inside the app. */
    private val styleSource: String,
    private val scope: CoroutineScope,
    private val main: CoroutineDispatcher,
    /** Answers the map from the regions kept on the device. */
    private val phone: Interceptor,
    /** The time of day, which outlives a restart: the pause between downloads does too. */
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val appContext = context.applicationContext
    private val pixelRatio = appContext.resources.displayMetrics.density
    private val store by lazy { appContext.getSharedPreferences(STORE, Context.MODE_PRIVATE) }
    private val ownStyle by lazy {
        if (styleSource.startsWith(ASSET)) appContext.assets.open(styleSource.removePrefix(ASSET)).use { it.readBytes() } else null
    }
    private val budget = DownloadBudget()
    private val manager by lazy {
        MapLibre.getInstance(appContext)
        // From here on every request of the map goes through the client that counts.
        HttpRequestUtil.setOkHttpClient(mapClient(budget, phone))
        // Told it has no network, the map library asks for nothing, not even for what the device has.
        MapLibre.setConnected(true)
        // The map server asks every app to say who it is. The map library already does: its
        // requests carry the app's name, version and package as the User-Agent.
        OfflineManager.getInstance(appContext)
    }

    /** The addresses the style reads from now. A part kept for others no longer serves it. */
    private val sources by lazy { ownStyle?.let(::styleSources) ?: styleSource }

    /** The part being made now. */
    private class Running(
        val region: OfflineRegion,
        val batch: Batch,
    )

    private var downloading: Running? = null

    /** What is being downloaded. Answers of the map library about any other are dropped. */
    private var current: Batch? = null

    /** Taken as soon as a download is asked for, before the map library has made its region. */
    private val place = DownloadPlace()

    /** How many resources the download under way has brought, for the watch on a stuck one. */
    private var brought = 0L
    private var watch: Job? = null

    /** Set when the app closes. A part the map library hands over after that is not started. */
    private var closed = false

    private val skipped = HashSet<MapArea>()

    /** Parts of a route's map that proved too heavy to keep. The next tap goes on to the part after. */
    val tooHeavy: Set<MapArea>
        get() = skipped.toSet()

    /** The addresses the map style reads from now. */
    val source: String
        get() = sources

    /** The parts kept on the device. */
    val kept =
        KeptList(
            manager = { manager },
            state = state,
            download =
                StoreWatch(
                    source = { sources },
                    making = { downloading?.region?.id },
                    claimed = { place.taken },
                    // The app was closed under a download and could not note when. The pause between
                    // downloads counts from now, so a restart is not a way around it.
                    cutShort = { store.edit { putLong(LAST_ENDED, clock()) } },
                ),
        )

    /** The part of the map on screen, as the map last reported it. */
    var visible: MapArea? = null

    private fun free(): Boolean {
        if (!kept.ready) {
            // The kept parts are still being read, or could not be. Asked again, and this tap waits.
            kept.load()
            return false
        }
        val last = store.getLong(LAST_ENDED, NEVER).takeIf { it != NEVER }
        return mayDownload(place.taken || downloading != null, clock(), last)
    }

    /** Downloads the part of the map on screen. */
    fun downloadVisible(name: String) {
        val area = visible
        when {
            !free() -> {
                state.refuse()
            }

            area == null -> {
                fail(Problem.MapDownload)
            }

            else -> {
                place.take()
                run(Batch(listOf(KeptMark(name.take(MAX_MAP_NAME), area, sources, done = false)), ofRoute = false))
            }
        }
    }

    /**
     * Takes the one place there is for a download, for the map of a route still to be cut.
     * Null, with the reason on screen, when another runs or the last one just ended, and
     * without one once the app closed: nothing would end it.
     */
    fun claim(routeId: String): DownloadPlace.Claim? {
        if (closed) return null
        if (!free()) {
            state.refuse()
            return null
        }
        state.update { it.copy(mapDownload = 0f, mapRoute = routeId, problem = null, note = null) }
        return place.take()
    }

    /** Whether the download taken with [claim] is still wanted, and no later one took its place. */
    fun holds(claim: DownloadPlace.Claim): Boolean = !closed && place.isHeldBy(claim)

    /** Ends a claim with nothing to download: the note says why. */
    fun settle(note: Note) {
        place.leave()
        // A refusal shown for a tap made while the route was being cut is over with this answer.
        state.update { it.copy(mapDownload = null, mapRoute = null, note = note, problem = it.problem?.takeUnless(Problem::isOfMaps)) }
    }

    /** Makes the parts of [batch], after [claim] or for the area on screen. */
    fun run(batch: Batch) {
        current = batch
        state.update { it.copy(mapDownload = 0f, problem = null, note = null) }
        // One allowance for the whole tap, so many parts are not a way around the limit.
        budget.open(MAX_BYTES_PER_DOWNLOAD)
        create(batch)
    }

    /** Makes the parts with these ids anew, for the map as it is now. The old ones no longer serve it. */
    fun again(ids: List<Long>) {
        val old =
            state.value.maps
                .filter { it.id in ids }
                .sortedBy { it.id }
        val first = old.firstOrNull() ?: return
        if (!free()) return state.refuse()
        val claim = place.take()
        val marks = old.map { KeptMark(it.name, it.area, sources, done = false, route = it.route) }
        state.update { it.copy(mapDownload = 0f, mapRoute = first.route?.routeId, problem = null, note = null) }
        kept.delete(
            then = { if (holds(claim)) run(Batch(marks, ofRoute = first.route != null)) },
            failed = { if (holds(claim)) fail(Problem.MapDownload) },
        ) { id, _ -> id in ids }
    }

    /** Stops the download under way. The part being made goes, those made before it stay. With [routeId] only when it is that route's. */
    fun cancel(routeId: String? = null) {
        if (!place.taken && downloading == null) return
        if (routeId != null && state.value.mapRoute != routeId) return
        val running = downloading
        running?.let { stop(it.region) }
        ended()
        running?.let { kept.remove(it.region) }
        state.update { it.copy(mapDownload = null, mapRoute = null) }
    }

    /**
     * Drops what the map library holds that no kept part uses. A download takes what is already
     * there without asking the server, so a map that is to be new has to go from here first.
     */
    fun clearUnused(then: () -> Unit) {
        manager.clearAmbientCache(
            object : OfflineManager.FileSourceCallback {
                override fun onSuccess() = then()

                override fun onError(message: String) = then()
            },
        )
    }

    private fun create(batch: Batch) {
        val mark = batch.mark
        val area = mark.area
        // The core answers the largest number there is for a box it cannot measure, so the
        // count is compared as the unsigned number it is.
        val tiles = areaTiles(area, MIN_ZOOM.toUByte(), MAX_ZOOM.toUByte())
        // A box across the 180th meridian is not one the map library takes.
        if (closed || tiles > MAX_TILES_PER_DOWNLOAD.toULong() || area.west > area.east) return fail(Problem.MapTooLarge)
        val style = ownStyle
        val address = style?.let(::styleAddress) ?: styleSource
        // Before the region is made: the store takes both in the order they are given.
        if (style != null) manager.putResourceWithUrl(address, style, 0, clock() / MS_PER_S + STYLE_KEPT_S, null, false)
        val bounds = LatLngBounds.from(area.north, area.east, area.south, area.west)
        manager.createOfflineRegion(
            OfflineTilePyramidRegionDefinition(address, bounds, MIN_ZOOM.toDouble(), MAX_ZOOM.toDouble(), pixelRatio),
            encodeKept(mark),
            object : OfflineManager.CreateOfflineRegionCallback {
                override fun onCreate(offlineRegion: OfflineRegion) {
                    if (!closed && current === batch) return start(Running(offlineRegion, batch))
                    // The app closed, or the route went, while the part was being made.
                    kept.remove(offlineRegion) {}
                }

                override fun onError(error: String) {
                    if (current === batch) fail(Problem.MapDownload)
                }
            },
        )
    }

    private fun start(running: Running) {
        val region = running.region
        downloading = running
        brought = 0
        // Noted at the start too: an app closed under a download has no later moment to note.
        store.edit { putLong(LAST_ENDED, clock()) }
        watch(region)
        region.setObserver(
            object : OfflineRegion.OfflineRegionObserver {
                override fun onStatusChanged(status: OfflineRegionStatus) = progressed(running, status)

                override fun onError(error: OfflineRegionError) {
                    // The library tries again by itself. Only the reason is logged: the message holds a URL.
                    Log.w(TAG, "A map download reported ${error.reason}")
                    // Not this one: the requests are refused because the download took all it may.
                    if (budget.spent()) abandon(region, Problem.MapTooLarge)
                }

                override fun mapboxTileCountLimitExceeded(limit: Long) = abandon(region, Problem.MapTooLarge)
            },
        )
        region.setDownloadState(OfflineRegion.STATE_ACTIVE)
    }

    private fun progressed(
        running: Running,
        status: OfflineRegionStatus,
    ) {
        if (downloading !== running) return
        when {
            // The count before the download is an estimate. These are what the server is asked for.
            status.completedTileCount > MAX_TILES_PER_DOWNLOAD ||
                status.completedResourceSize > MAX_BYTES_PER_DOWNLOAD - BYTES_ON_THEIR_WAY -> {
                abandon(running.region, Problem.MapTooLarge)
            }

            status.isComplete -> {
                finish(running)
            }

            else -> {
                // The time a download may bring nothing counts from the last thing it brought.
                if (status.completedResourceCount > brought) watch(running.region)
                brought = status.completedResourceCount
                val part = downloadShare(status.completedResourceCount, status.requiredResourceCount) ?: 0f
                // Over all the parts of the tap, so the bar moves once from end to end.
                val share = (running.batch.index + part) / running.batch.marks.size
                state.update { if (it.mapDownload == share) it else it.copy(mapDownload = share) }
            }
        }
    }

    /** Writes on the part that it is whole. Until that is stored the part is not over. */
    private fun finish(running: Running) {
        val region = running.region
        val mark = running.batch.mark.copy(done = true)
        stop(region)
        region.updateMetadata(
            encodeKept(mark),
            object : OfflineRegion.OfflineRegionUpdateMetadataCallback {
                override fun onUpdate(metadata: ByteArray) {
                    if (downloading === running) advance(running.batch)
                }

                override fun onError(error: String) = abandon(region, Problem.MapDownload)
            },
        )
    }

    /** Goes on to the next part while the allowance of the tap lasts, or ends the download. */
    private fun advance(batch: Batch) {
        val more = batch.index < batch.marks.lastIndex
        if (more && (budget.current?.left() ?: 0) > BYTES_ON_THEIR_WAY) {
            batch.index++
            downloading = null
            create(batch)
        } else {
            val whole = !batch.ofRoute || (!more && batch.mark.route?.whole == true)
            val note = if (whole) Note.MapSaved else Note.MapKeptPartly
            ended()
            // A refusal shown for a tap made meanwhile is over with the download it was about.
            state.update { it.copy(mapDownload = null, mapRoute = null, note = note, problem = it.problem?.takeUnless(Problem::isOfMaps)) }
        }
        kept.load()
    }

    private fun stop(region: OfflineRegion) {
        watch?.cancel()
        watch = null
        // The download is stopped first: its answers still arriving stay counted until then.
        region.setDownloadState(OfflineRegion.STATE_INACTIVE)
        region.setObserver(null)
    }

    /**
     * Stops a download and removes the part that was being made: half an area is not kept.
     * The parts made before this one stay.
     */
    private fun abandon(
        region: OfflineRegion,
        problem: Problem,
    ) {
        val running = downloading?.takeIf { it.region.id == region.id } ?: return
        val batch = running.batch
        // The allowance of the tap ran out under a later part: what came before is good news.
        val partly = problem == Problem.MapTooLarge && batch.index > 0
        val alone = batch.ofRoute && !partly
        if (alone && problem == Problem.MapTooLarge) skipped += batch.mark.area
        stop(region)
        ended()
        kept.remove(region)
        if (partly) {
            state.update { it.copy(mapDownload = null, mapRoute = null, note = Note.MapKeptPartly) }
        } else {
            fail(problem)
        }
    }

    /** Ends a try that started nothing, or whose download was already stopped. */
    fun fail(problem: Problem) {
        ended()
        state.update { it.copy(mapDownload = null, mapRoute = null, problem = problem) }
    }

    private fun ended() {
        // The time of the last download counts only when one had started.
        if (current != null) store.edit { putLong(LAST_ENDED, clock()) }
        budget.close()
        current = null
        downloading = null
        place.leave()
    }

    /**
     * Gives up a download that stopped bringing anything. The map library tries again by
     * itself for as long as it is let, with nothing on screen but a bar that does not move.
     */
    private fun watch(region: OfflineRegion) {
        watch?.cancel()
        watch =
            scope.launch(main) {
                delay(STALL_MS)
                abandon(region, Problem.MapDownload)
            }
    }

    /**
     * Stops the download under way, when the app is closed under it. The map library would go
     * on with nobody watching, and the next start would find half a map and a second download.
     */
    fun close() {
        closed = true
        val running = downloading
        if (running == null && !place.taken) return
        running?.let { stop(it.region) }
        ended()
        running?.let { kept.remove(it.region) {} }
        state.update { it.copy(mapDownload = null, mapRoute = null) }
    }
}
