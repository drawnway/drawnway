package app.drawnway

import android.util.Log
import app.drawnway.core.MapArea
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.offline.OfflineRegion
import org.maplibre.android.offline.OfflineRegionStatus

private const val TAG = "OfflineMaps"

/** A part of the map kept on the device. */
data class OfflineArea(
    val id: Long,
    val name: String,
    val bytes: Long,
    val area: MapArea,
    /** False for a part downloaded for map addresses the style no longer reads from. */
    val current: Boolean = true,
    /** Set on a part of a route's map. */
    val route: RoutePiece? = null,
)

/** What the store of the map library says about a download under way. */
internal class StoreWatch(
    /** The addresses the style reads from now. */
    val source: () -> String,
    /** The part being made now, which is not listed yet. */
    val making: () -> Long?,
    /** Whether a download was asked for and has not ended. */
    val claimed: () -> Boolean,
    /** A part left half made was found: a download was cut short by the app closing. */
    val cutShort: () -> Unit,
)

/**
 * The parts of the map in the store of the map library, as the screen lists them. Used from the
 * main thread only, which is also where the map library answers.
 */
internal class KeptList(
    private val manager: () -> OfflineManager,
    private val state: MutableStateFlow<UiState>,
    private val download: StoreWatch,
) {
    /** Counts the times the list was asked for. Only the answer to the last one is shown. */
    private var loads = 0

    /** False until the kept parts were read once. Until then nobody knows what is missing. */
    var ready = false
        private set

    fun load() {
        val load = ++loads
        regions { measure(it, load) }
    }

    /** Hands over the parts in the store, each with what the app wrote on it, or says [failed]. */
    fun regions(
        failed: () -> Unit = {},
        then: (List<Pair<OfflineRegion, KeptMark?>>) -> Unit,
    ) {
        manager().listOfflineRegions(
            object : OfflineManager.ListOfflineRegionsCallback {
                override fun onList(offlineRegions: Array<OfflineRegion>?) =
                    then(offlineRegions.orEmpty().map { it to decodeKept(it.metadata) })

                override fun onError(error: String) {
                    Log.w(TAG, "The kept maps could not be listed")
                    failed()
                }
            },
        )
    }

    /**
     * Removes the parts [pick] takes, and says when the store has answered for all of them.
     * [failed] says the parts could not be listed, so none was removed.
     */
    fun delete(
        then: () -> Unit = {},
        failed: () -> Unit = {},
        pick: (Long, KeptMark?) -> Boolean,
    ) = regions(failed) { found ->
        val leaving = found.filter { (region, mark) -> pick(region.id, mark) }
        var left = leaving.size
        if (left == 0) then()
        leaving.forEach { (region, _) ->
            remove(region) {
                load()
                if (--left == 0) then()
            }
        }
    }

    fun remove(
        region: OfflineRegion,
        done: () -> Unit = ::load,
    ) {
        region.delete(
            object : OfflineRegion.OfflineRegionDeleteCallback {
                override fun onDelete() = done()

                override fun onError(error: String) {
                    Log.w(TAG, "A kept map could not be deleted")
                    done()
                }
            },
        )
    }

    /** Asks each kept area for its size, and shows them once all have answered. */
    private fun measure(
        regions: List<Pair<OfflineRegion, KeptMark?>>,
        load: Int,
    ) {
        val making = download.making()
        val source = download.source()
        val found = sortFound(regions.filter { it.first.id != making }, source)
        // Not while a part is being made, which would be the one found here as cut short.
        if (!download.claimed() || making != null) {
            found.gone.forEach { remove(it) {} }
            if (found.cutShort) download.cutShort()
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
                                OfflineArea(part.id, mark.name, sizes[part.id] ?: 0, mark.area, mark.source == source, mark.route)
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
}
