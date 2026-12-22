package app.drawnway

import app.drawnway.core.MapArea
import app.drawnway.core.RouteAreas

/**
 * How far to each side of a route its map is kept. Narrow on purpose: the driver stays on the
 * line, and every meter of margin is asked of the shared map server.
 */
internal const val ROUTE_MARGIN_M = 500.0

/** A map older than this is offered to be checked again. Roads change slowly. */
internal const val MAP_STALE_MS = 90L * 24 * 60 * 60 * 1000

/** A part of a route's map that one download is to make. */
internal data class PlannedPart(
    val area: MapArea,
    /** How far the route has its map once this part is kept, in meters. */
    val coveredMeters: Double,
    /** Whether this part is the last one missing. */
    val whole: Boolean,
)

/** The first of [parts] whose tiles together stay within [limit]. */
internal fun <T> withinTiles(
    parts: List<T>,
    limit: Long,
    tiles: (T) -> ULong,
): List<T> {
    val most = limit.toULong()
    var taken = 0uL
    return parts.takeWhile { part ->
        // A part that cannot be measured counts as the largest number: held to one past the limit, so the sum does not wrap.
        taken += minOf(tiles(part), most + 1uL)
        taken <= most
    }
}

/** What one download makes of a route cut into [cut], with [done] already kept. */
internal fun planRoute(
    cut: RouteAreas,
    done: Set<MapArea>,
    tooHeavy: Set<MapArea>,
    tiles: (MapArea) -> ULong,
    covered: (List<MapArea>) -> Double,
): List<PlannedPart> {
    val missing = cut.areas.filter { it !in done && it !in tooHeavy }
    val kept = done.toMutableSet()
    return withinTiles(missing, MAX_TILES_PER_DOWNLOAD, tiles).map { area ->
        kept += area
        PlannedPart(area, covered(kept.toList()), cut.complete && cut.areas.all { it in kept })
    }
}

/** What the screen says of the map of one route. */
internal sealed interface RouteMap {
    data object NotKept : RouteMap

    data class Downloading(
        val share: Float,
    ) : RouteMap

    /** [stale] when it is old, or made for other map addresses. */
    data class Kept(
        val stale: Boolean,
    ) : RouteMap

    data class Partly(
        val coveredMeters: Double,
        val totalMeters: Double,
        val stale: Boolean,
    ) : RouteMap
}

internal fun OfflineArea.isOld(nowMs: Long): Boolean = route != null && nowMs - route.keptAtMs > MAP_STALE_MS

internal fun routeMap(
    routeId: String,
    state: UiState,
    nowMs: Long,
): RouteMap {
    val share = state.mapDownload
    val parts = state.maps.filter { it.route?.routeId == routeId }
    // The store numbers parts as they are made, so the newest says how far the map reaches.
    val latest = parts.maxByOrNull { it.id }?.route
    val stale = parts.any { !it.current || it.isOld(nowMs) }
    return when {
        state.mapRoute == routeId && share != null -> RouteMap.Downloading(share)
        latest == null -> RouteMap.NotKept
        latest.whole -> RouteMap.Kept(stale)
        else -> RouteMap.Partly(minOf(latest.coveredMeters, latest.totalMeters), latest.totalMeters, stale)
    }
}

/** The routes that have something to mark in the list, by id. */
internal fun routeMaps(
    state: UiState,
    nowMs: Long,
): Map<String, RouteMap> =
    (state.maps.mapNotNull { it.route?.routeId } + listOfNotNull(state.mapRoute))
        .toSet()
        .associateWith { routeMap(it, state, nowMs) }

/** One line of the list of kept maps: an area, or all the parts of one route. */
internal data class KeptEntry(
    val ids: List<Long>,
    val name: String,
    val bytes: Long,
    val outdated: Boolean,
)

internal fun keptEntries(maps: List<OfflineArea>): List<KeptEntry> =
    maps
        .groupBy { it.route?.routeId ?: it.id.toString() }
        .values
        .map { parts ->
            KeptEntry(parts.map { it.id }, parts.first().name, parts.sumOf { it.bytes }, parts.any { !it.current })
        }
