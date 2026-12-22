package app.drawnway

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import app.drawnway.core.MapArea
import app.drawnway.core.Point
import app.drawnway.core.areaTiles
import app.drawnway.core.routeAreas
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
private const val MAX_TILES_PER_ROUTE_PART = 100L

/** A pause after each download, so taps in a row do not reach the server as one long run. */
internal const val DOWNLOAD_GAP_MS = 30_000L

/** The map server has tiles down to this zoom. Closer views are drawn from them. */
private const val MIN_ZOOM = 0
private const val MAX_ZOOM = 14

/** How far to each side of a route its map is kept. */
private const val ROUTE_MARGIN_M = 2_000.0
private const val MAX_NAME = 80

/** A style inside the app, which a download cannot read from where it is. */
private const val ASSET = "asset://"
private const val STYLE_KEPT_S = 10L * 365 * 24 * 3600
private const val MS_PER_S = 1_000L

/** A download that brought nothing for this long is given up, with a message. */
private const val STALL_MS = 45_000L

private const val STORE = "offline_maps"
private const val LAST_ENDED = "last_ended"
private const val NEVER = -1L

/** A part of the map kept on the device. */
data class OfflineArea(
    val id: Long,
    val name: String,
    val bytes: Long,
    val area: MapArea,
    /** False for a part downloaded for map addresses the style no longer reads from. */
    val current: Boolean = true,
)

/** The name a part of a route's map is shown under. The count is kept whole, the route name gives way. */
internal fun routePartName(
    route: String,
    part: Int,
    parts: Int,
): String {
    val count = " $part/$parts"
    return route.take(MAX_NAME - count.length) + count
}

/**
 * What to say when no part of a route's map is left to download: that all of it is kept, or
 * that it is kept in part. Null when no part is kept at all, as when its only part was too
 * heavy: then there is nothing to report as kept.
 */
internal fun routeMapNote(
    kept: Set<MapArea>,
    tooHeavy: Set<MapArea>,
    parts: List<MapArea>,
    complete: Boolean,
): Note? =
    when {
        parts.none { it in kept } -> null
        complete && parts.none { it in tooHeavy } -> Note.MapKept
        else -> Note.MapKeptPartly
    }

/**
 * The first part of a route's map that is not on the device, counted from 1, or null when all
 * are. A part is known by the box it covers, not by a name: the same route driven the other way,
 * or another route of the same name, is cut into other boxes.
 */
internal fun nextRoutePart(
    kept: Set<MapArea>,
    parts: List<MapArea>,
): Int? = parts.indexOfFirst { it !in kept }.takeIf { it >= 0 }?.plus(1)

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

/**
 * Keeps parts of the map on the device, so a route still has its streets with no network. The
 * map library does the download and the storage. This class starts one download at a time,
 * holds it to the limits of the map server and shows what is kept.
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
    private val compute: CoroutineDispatcher,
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
        HttpRequestUtil.setOkHttpClient(mapClient(budget))
        // The map server asks every app to say who it is. The map library already does: its
        // requests carry the app's name, version and package as the User-Agent.
        OfflineManager.getInstance(appContext)
    }

    /** The addresses the style reads from now. A part kept for others no longer serves it. */
    private val sources by lazy { ownStyle?.let(::styleSources) ?: styleSource }

    /** A download under way: the part being made and what will be written on it. */
    private class Running(
        val region: OfflineRegion,
        val mark: KeptMark,
        /** A part of a route's map, which nobody can zoom in on to make smaller. */
        val ofRoute: Boolean,
    )

    private var downloading: Running? = null

    /** Set as soon as a download is asked for, before the map library has made its region. */
    private var asked = false

    /** How many resources the download under way has brought, for the watch on a stuck one. */
    private var brought = 0L
    private var watch: Job? = null

    /** Counts the times the list was asked for. Only the answer to the last one is shown. */
    private var loads = 0

    /** False until the kept parts were read once. Until then nobody knows what is missing. */
    private var ready = false

    /** Set when the app closes. A part the map library hands over after that is not started. */
    private var closed = false

    /** Parts of a route's map that proved too heavy to keep. The next tap goes on to the part after. */
    private val tooHeavy = HashSet<MapArea>()

    /** The part of the map on screen, as the map last reported it. */
    var visible: MapArea? = null

    fun load() {
        val load = ++loads
        manager.listOfflineRegions(
            object : OfflineManager.ListOfflineRegionsCallback {
                override fun onList(offlineRegions: Array<OfflineRegion>?) = measure(offlineRegions.orEmpty().toList(), load)

                override fun onError(error: String) = Log.w(TAG, "The kept maps could not be listed").let {}
            },
        )
    }

    /** Asks each kept area for its size, and shows them once all have answered. */
    private fun measure(
        regions: List<OfflineRegion>,
        load: Int,
    ) {
        val found = sortFound(regions.filter { it.id != downloading?.region?.id }.map { it to decodeKept(it.metadata) }, sources)
        // Not while a part is being made, which would be the one found here as cut short.
        if (!asked || downloading != null) {
            found.gone.forEach { remove(it, thenLoad = false) }
            // The app was closed under a download and could not note when. The pause between
            // downloads counts from now, so a restart is not a way around it.
            if (found.cutShort) store.edit { putLong(LAST_ENDED, clock()) }
        }
        val kept = found.shown
        if (kept.isEmpty()) publish(emptyList(), load)
        val sizes = mutableMapOf<Long, Long>()
        for ((region, _) in kept) {
            region.getStatus(
                object : OfflineRegion.OfflineRegionStatusCallback {
                    override fun onStatus(status: OfflineRegionStatus?) = answered(status?.completedResourceSize ?: 0)

                    override fun onError(error: String?) = answered(0)

                    private fun answered(bytes: Long) {
                        sizes[region.id] = bytes
                        if (sizes.size < kept.size) return
                        publish(
                            kept.map { (part, mark) ->
                                OfflineArea(part.id, mark.name, sizes[part.id] ?: 0, mark.area, mark.source == sources)
                            },
                            load,
                        )
                    }
                },
            )
        }
    }

    private fun publish(
        areas: List<OfflineArea>,
        load: Int,
    ) {
        // An answer that took long must not put back what a later one already replaced.
        if (load != loads) return
        ready = true
        state.update { it.copy(maps = areas.sortedByDescending(OfflineArea::id)) }
    }

    private fun free(): Boolean {
        if (!ready) {
            // The kept parts are still being read, or could not be. Asked again, and this tap waits.
            load()
            return false
        }
        val last = store.getLong(LAST_ENDED, NEVER).takeIf { it != NEVER }
        return mayDownload(asked || downloading != null, clock(), last)
    }

    /** Downloads the part of the map on screen. */
    fun downloadVisible(name: String) {
        val area = visible
        when {
            !free() -> refuse()
            area == null -> fail(Problem.MapDownload)
            else -> create(KeptMark(name.take(MAX_NAME), area, sources, done = false), ofRoute = false)
        }
    }

    /** Downloads the next part of the map along a route. One tap, one part: the server's terms ask for that. */
    fun downloadRoutePart(
        line: List<Point>,
        route: String,
    ) {
        if (!free()) return refuse()
        asked = true
        state.update { it.copy(mapDownload = 0f, problem = null, note = null) }
        scope.launch(main) {
            // A long route takes a while to cut, so not on the thread that draws.
            val cut =
                withContext(compute) {
                    routeAreas(line, ROUTE_MARGIN_M, MIN_ZOOM.toUByte(), MAX_ZOOM.toUByte(), MAX_TILES_PER_ROUTE_PART.toULong())
                }
            // A part kept for other map addresses is downloaded again. One too heavy is passed.
            val kept =
                state.value.maps
                    .filter(OfflineArea::current)
                    .mapTo(HashSet(), OfflineArea::area)
            val next = nextRoutePart(kept + tooHeavy, cut.areas)
            when {
                cut.areas.isEmpty() -> {
                    fail(Problem.MapDownload)
                }

                // Nothing left to ask for. That is good news only when some of it is on the device.
                next == null -> {
                    routeMapNote(kept, tooHeavy, cut.areas, cut.complete)?.let(::nothingLeft) ?: fail(Problem.MapTooLarge)
                }

                else -> {
                    create(KeptMark(routePartName(route, next, cut.areas.size), cut.areas[next - 1], sources, done = false), ofRoute = true)
                }
            }
        }
    }

    /** Says that every part of the route's map is kept, or as many as the app keeps of one route. */
    private fun nothingLeft(note: Note) {
        asked = false
        // A refusal shown for a tap made while the route was being cut is over with this answer.
        state.update {
            it.copy(
                mapDownload = null,
                note = note,
                problem = it.problem?.takeUnless(Problem::isOfMaps),
            )
        }
    }

    private fun create(
        mark: KeptMark,
        ofRoute: Boolean,
    ) {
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
        asked = true
        state.update { it.copy(mapDownload = 0f, problem = null, note = null) }
        val bounds = LatLngBounds.from(area.north, area.east, area.south, area.west)
        manager.createOfflineRegion(
            OfflineTilePyramidRegionDefinition(address, bounds, MIN_ZOOM.toDouble(), MAX_ZOOM.toDouble(), pixelRatio),
            encodeKept(mark),
            object : OfflineManager.CreateOfflineRegionCallback {
                override fun onCreate(offlineRegion: OfflineRegion) {
                    if (!closed) return start(Running(offlineRegion, mark, ofRoute))
                    // The app closed while the part was being made. Nobody is left to watch it.
                    ended()
                    remove(offlineRegion, thenLoad = false)
                }

                override fun onError(error: String) = fail(Problem.MapDownload)
            },
        )
    }

    private fun start(running: Running) {
        val region = running.region
        downloading = running
        brought = 0
        // Noted at the start too: an app closed under a download has no later moment to note.
        store.edit { putLong(LAST_ENDED, clock()) }
        budget.open(MAX_BYTES_PER_DOWNLOAD)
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
                val share = downloadShare(status.completedResourceCount, status.requiredResourceCount) ?: 0f
                state.update { if (it.mapDownload == share) it else it.copy(mapDownload = share) }
            }
        }
    }

    /** Writes on the part that it is whole. Until that is stored the download is not over. */
    private fun finish(running: Running) {
        val region = running.region
        stop(region)
        region.updateMetadata(
            encodeKept(running.mark.copy(done = true)),
            object : OfflineRegion.OfflineRegionUpdateMetadataCallback {
                override fun onUpdate(metadata: ByteArray) {
                    if (downloading !== running) return
                    ended()
                    // A refusal shown for a tap made meanwhile is over with the download it was about.
                    state.update { it.copy(mapDownload = null, note = Note.MapSaved, problem = it.problem?.takeUnless(Problem::isOfMaps)) }
                    load()
                }

                override fun onError(error: String) = abandon(region, Problem.MapDownload)
            },
        )
    }

    private fun stop(region: OfflineRegion) {
        watch?.cancel()
        watch = null
        // The download is stopped first: its answers still arriving stay counted until then.
        region.setDownloadState(OfflineRegion.STATE_INACTIVE)
        budget.close()
        region.setObserver(null)
    }

    /** Stops a download and removes what it brought: half an area is not kept. */
    private fun abandon(
        region: OfflineRegion,
        problem: Problem,
    ) {
        val running = downloading?.takeIf { it.region.id == region.id } ?: return
        if (problem == Problem.MapTooLarge && running.ofRoute) tooHeavy += running.mark.area
        stop(region)
        ended()
        remove(region)
        fail(problem)
    }

    fun delete(id: Long) {
        manager.listOfflineRegions(
            object : OfflineManager.ListOfflineRegionsCallback {
                override fun onList(offlineRegions: Array<OfflineRegion>?) {
                    offlineRegions.orEmpty().firstOrNull { it.id == id }?.let(::remove)
                }

                override fun onError(error: String) = Log.w(TAG, "The kept maps could not be listed").let {}
            },
        )
    }

    private fun remove(
        region: OfflineRegion,
        thenLoad: Boolean = true,
    ) {
        region.delete(
            object : OfflineRegion.OfflineRegionDeleteCallback {
                override fun onDelete() {
                    if (thenLoad) load()
                }

                override fun onError(error: String) {
                    Log.w(TAG, "A kept map could not be deleted")
                    if (thenLoad) load()
                }
            },
        )
    }

    /** Ends a try that started nothing, or whose download was already stopped. */
    private fun fail(problem: Problem) {
        asked = false
        state.update { it.copy(mapDownload = null, problem = problem) }
    }

    private fun ended() {
        downloading = null
        asked = false
        store.edit { putLong(LAST_ENDED, clock()) }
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

    /** Says why nothing started. The download that is running, if any, goes on. */
    private fun refuse() {
        state.update { it.copy(problem = Problem.MapWait) }
    }

    /**
     * Stops the download under way, when the app is closed under it. The map library would go
     * on with nobody watching, and the next start would find half a map and a second download.
     */
    fun close() {
        closed = true
        val running = downloading
        if (running == null && !asked) return
        running?.let { stop(it.region) }
        ended()
        running?.let { remove(it.region, thenLoad = false) }
        state.update { it.copy(mapDownload = null) }
    }
}
