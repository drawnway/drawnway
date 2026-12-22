package app.drawnway

import android.content.Context
import android.os.SystemClock
import android.util.Log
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
import org.maplibre.android.MapLibre
import org.maplibre.android.geometry.LatLngBounds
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

/** A pause after each download, so taps in a row do not reach the server as one long run. */
internal const val DOWNLOAD_GAP_MS = 30_000L

/** The map server has tiles down to this zoom. Closer views are drawn from them. */
private const val MIN_ZOOM = 0
private const val MAX_ZOOM = 14

/** How far to each side of a route its map is kept. */
private const val ROUTE_MARGIN_M = 2_000.0
private const val MAX_NAME = 80

/**
 * The name the app's own map style goes by in the map library's store. A download reads its
 * style from an address, and the style ships inside the app, so it is put in the store under
 * this one first. The address is of a kind that never leads anywhere: nothing is asked of it.
 */
private const val STYLE_URL = "https://style.drawnway.invalid/driving.json"
private const val STYLE_KEPT_S = 10L * 365 * 24 * 3600
private const val MS_PER_S = 1_000L

/** A download that brought nothing for this long is given up, with a message. */
private const val STALL_MS = 45_000L

/** A part of the map kept on the device. */
data class OfflineArea(
    val id: Long,
    val name: String,
    val bytes: Long,
)

/** The name a part of a route's map is kept under, which is also how a part is found again. */
internal fun routePartName(
    route: String,
    part: Int,
    parts: Int,
): String = "${route.take(MAX_NAME)} $part/$parts"

/** The first part of a route's map that is not on the device, counted from 1, or null when all are. */
internal fun nextRoutePart(
    kept: Collection<String>,
    route: String,
    parts: Int,
): Int? = (1..parts).firstOrNull { routePartName(route, it, parts) !in kept }

/**
 * Whether a download may start at [nowMs]: one at a time, and not right after another. The map
 * server is free and shared, and an app that asks too much of it gets everyone using it refused.
 */
internal fun mayDownload(
    running: Boolean,
    nowMs: Long,
    lastEndedMs: Long?,
): Boolean = !running && (lastEndedMs == null || nowMs - lastEndedMs >= DOWNLOAD_GAP_MS)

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
    /** Where the map style is in the app's assets. */
    private val styleAsset: String,
    private val scope: CoroutineScope,
    private val main: CoroutineDispatcher,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private val appContext = context.applicationContext
    private val pixelRatio = appContext.resources.displayMetrics.density
    private val style by lazy { appContext.assets.open(styleAsset).use { it.readBytes() } }
    private val manager by lazy {
        MapLibre.getInstance(appContext)
        // The map server asks every app to say who it is. The map library already does: its
        // requests carry the app's name, version and package as the User-Agent.
        OfflineManager.getInstance(appContext)
    }
    private var downloading: OfflineRegion? = null

    /** Set as soon as a download is asked for, before the map library has made its region. */
    private var asked = false

    /** How many resources the download under way has brought, for the watch on a stuck one. */
    private var brought = 0L
    private var watch: Job? = null
    private var lastEndedMs: Long? = null

    /** The part of the map on screen, as the map last reported it. */
    var visible: MapArea? = null

    fun load() {
        manager.listOfflineRegions(
            object : OfflineManager.ListOfflineRegionsCallback {
                override fun onList(offlineRegions: Array<OfflineRegion>?) = measure(offlineRegions.orEmpty().toList())

                override fun onError(error: String) = Log.w(TAG, "The kept maps could not be listed").let {}
            },
        )
    }

    /** Asks each kept area for its size, and shows them once all have answered. */
    private fun measure(regions: List<OfflineRegion>) {
        // One being downloaded is not kept yet.
        val kept = regions.filter { it.id != downloading?.id }
        if (kept.isEmpty()) state.update { it.copy(maps = emptyList()) }
        val sizes = mutableMapOf<Long, Long>()
        for (region in kept) {
            region.getStatus(
                object : OfflineRegion.OfflineRegionStatusCallback {
                    override fun onStatus(status: OfflineRegionStatus?) {
                        // One cut short, by the app closing under it, is half a map: it goes.
                        if (status?.isComplete == false) remove(region, thenLoad = false)
                        answered(region.id, status?.completedResourceSize?.takeIf { status.isComplete })
                    }

                    override fun onError(error: String?) = answered(region.id, 0)

                    private fun answered(
                        id: Long,
                        bytes: Long?,
                    ) {
                        sizes[id] = bytes ?: CUT_SHORT
                        if (sizes.size < kept.size) return
                        val areas =
                            kept
                                .filter { sizes[it.id] != CUT_SHORT }
                                .map { OfflineArea(it.id, it.metadata.decodeToString(), sizes[it.id] ?: 0) }
                        state.update { it.copy(maps = areas.sortedByDescending(OfflineArea::id)) }
                    }
                },
            )
        }
    }

    /** Downloads the part of the map on screen. */
    fun downloadVisible(name: String) {
        val area = visible
        if (area == null) fail(Problem.MapDownload) else download(area, name)
    }

    /** How many downloads the map along [line] takes, and which one is next, or null when all are kept. */
    fun routeParts(
        line: List<Point>,
        route: String,
    ): RouteMap? {
        val areas = routeAreas(line, ROUTE_MARGIN_M, MIN_ZOOM.toUByte(), MAX_ZOOM.toUByte(), MAX_TILES_PER_DOWNLOAD.toULong())
        if (areas.isEmpty()) return null
        val next = nextRoutePart(state.value.maps.map(OfflineArea::name), route, areas.size)
        return RouteMap(next, areas.size, next?.let { areas[it - 1] })
    }

    /** Downloads the next part of the map along a route. One tap, one part: the server's terms ask for that. */
    fun downloadRoutePart(
        line: List<Point>,
        route: String,
    ) {
        val map = routeParts(line, route)
        val next = map?.next
        val area = map?.area
        if (map != null && next != null && area != null) download(area, routePartName(route, next, map.parts))
    }

    private fun download(
        area: MapArea,
        name: String,
    ) {
        if (!mayDownload(asked || downloading != null, clock(), lastEndedMs)) return refuse()
        val tiles = areaTiles(area, MIN_ZOOM.toUByte(), MAX_ZOOM.toUByte()).toLong()
        // A box across the 180th meridian is not one the map library takes.
        if (tiles > MAX_TILES_PER_DOWNLOAD || area.west > area.east) return fail(Problem.MapTooLarge)
        val bounds = LatLngBounds.from(area.north, area.east, area.south, area.west)
        val definition = OfflineTilePyramidRegionDefinition(STYLE_URL, bounds, MIN_ZOOM.toDouble(), MAX_ZOOM.toDouble(), pixelRatio)
        // Before the region is made: the store takes both in the order they are given.
        manager.putResourceWithUrl(STYLE_URL, style, 0, wallClockS() + STYLE_KEPT_S, null, false)
        asked = true
        state.update { it.copy(mapDownload = 0f, problem = null, note = null) }
        manager.createOfflineRegion(
            definition,
            name.take(MAX_NAME).encodeToByteArray(),
            object : OfflineManager.CreateOfflineRegionCallback {
                override fun onCreate(offlineRegion: OfflineRegion) = start(offlineRegion)

                override fun onError(error: String) = fail(Problem.MapDownload)
            },
        )
    }

    private fun start(region: OfflineRegion) {
        downloading = region
        brought = 0
        watch(region)
        region.setObserver(
            object : OfflineRegion.OfflineRegionObserver {
                override fun onStatusChanged(status: OfflineRegionStatus) = progressed(region, status)

                override fun onError(error: OfflineRegionError) {
                    // The library tries again by itself. Only the reason is logged: the message holds a URL.
                    Log.w(TAG, "A map download reported ${error.reason}")
                }

                override fun mapboxTileCountLimitExceeded(limit: Long) = abandon(region, Problem.MapTooLarge)
            },
        )
        region.setDownloadState(OfflineRegion.STATE_ACTIVE)
    }

    private fun progressed(
        region: OfflineRegion,
        status: OfflineRegionStatus,
    ) {
        if (downloading?.id != region.id) return
        when {
            // The count before the download is an estimate. These are what the server is asked for.
            status.completedTileCount > MAX_TILES_PER_DOWNLOAD || status.completedResourceSize > MAX_BYTES_PER_DOWNLOAD -> {
                abandon(region, Problem.MapTooLarge)
            }

            status.isComplete -> {
                region.setDownloadState(OfflineRegion.STATE_INACTIVE)
                region.setObserver(null)
                ended()
                // A refusal shown for a tap made meanwhile is over with the download it was about.
                state.update { it.copy(mapDownload = null, note = Note.MapSaved, problem = it.problem.takeUnless(Problem::isOfMaps)) }
                load()
            }

            else -> {
                brought = status.completedResourceCount
                val share = downloadShare(status.completedResourceCount, status.requiredResourceCount) ?: 0f
                state.update { if (it.mapDownload == share) it else it.copy(mapDownload = share) }
            }
        }
    }

    /** Stops a download and removes what it brought: half an area is not kept. */
    private fun abandon(
        region: OfflineRegion,
        problem: Problem,
    ) {
        if (downloading?.id != region.id) return
        region.setDownloadState(OfflineRegion.STATE_INACTIVE)
        region.setObserver(null)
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

    private fun fail(problem: Problem) {
        // Also when the region was never made: the next try is not held back by this one.
        asked = false
        state.update { it.copy(mapDownload = null, problem = problem) }
    }

    private fun ended() {
        watch?.cancel()
        watch = null
        downloading = null
        asked = false
        lastEndedMs = clock()
    }

    /**
     * Gives up a download that stopped bringing anything. The map library tries again by
     * itself for as long as it is let, with nothing on screen but a bar that does not move.
     */
    private fun watch(region: OfflineRegion) {
        watch?.cancel()
        watch =
            scope.launch(main) {
                var seen = -1L
                while (brought != seen) {
                    seen = brought
                    delay(STALL_MS)
                }
                abandon(region, Problem.MapDownload)
            }
    }

    /** Says why nothing started. The download that is running, if any, goes on. */
    private fun refuse() {
        state.update { it.copy(problem = Problem.MapWait) }
    }
}

/** Marks an area whose download never finished, among the sizes of the kept ones. */
private const val CUT_SHORT = -1L

private fun wallClockS(): Long = System.currentTimeMillis() / MS_PER_S

/** What the map along a route still needs: the part to download next, of how many. */
internal data class RouteMap(
    /** Counted from 1. Null when every part is on the device. */
    val next: Int?,
    val parts: Int,
    val area: MapArea?,
)
