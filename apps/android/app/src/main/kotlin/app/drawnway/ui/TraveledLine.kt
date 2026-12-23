package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.drawnway.core.DriveState
import app.drawnway.core.Point
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import org.maplibre.geojson.Point as GeoPoint

private const val NEAR_SOURCE = "dw-route-near"
private const val PART = "part"
private const val BEHIND = "behind"
private const val AHEAD = "ahead"
private const val SHARE_STEPS = 1_000f
private const val EARTH_RADIUS_M = 6_371_008.8

/**
 * The map colors the whole line through a ramp of a fixed number of steps, so on a long route
 * one step is hundreds of meters. Around the vehicle the line is drawn again, cut exactly where
 * the vehicle is, over this share of the route to each side and never less than [NEAR_MIN_M].
 */
private const val NEAR_SHARE = 1.0 / 64.0
private const val NEAR_MIN_M = 150.0

/** The exact piece around the vehicle, drawn over the route line with the same width. [paintRoute] colors it. */
internal fun addNearLayer(style: Style) {
    style.addSource(GeoJsonSource(NEAR_SOURCE))
    style.addUnderNames(
        LineLayer(NEAR_LAYER, NEAR_SOURCE).withProperties(
            PropertyFactory.lineWidth(routeWidth()),
            // Flat ends: a round one would reach past the cut and over the other color.
            PropertyFactory.lineCap(Property.LINE_CAP_BUTT),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ),
    )
}

private const val NEAR_LAYER = "dw-route-near-line"

/** Colors every line that shows the way with [route] in [casing], the colors the theme and the driver's choices give them. */
private fun paintRoute(
    style: Style,
    route: Int,
    casing: Int,
) {
    style.getLayerAs<LineLayer>(ROUTE_CASING_LAYER)?.setProperties(PropertyFactory.lineColor(casing))
    style.getLayerAs<LineLayer>(ROUTE_LINE_LAYER)?.setProperties(PropertyFactory.lineColor(route))
    style.getLayerAs<LineLayer>(TO_PLACE_LAYER)?.setProperties(PropertyFactory.lineColor(route))
    style.getLayerAs<LineLayer>(NEAR_LAYER)?.setProperties(
        PropertyFactory.lineColor(
            Expression.match(
                Expression.get(PART),
                Expression.color(route),
                Expression.stop(BEHIND, Expression.color(TraveledGray.toArgb())),
            ),
        ),
    )
}

/** Grays the part of the line already driven, so what is left stands out. */
@Composable
internal fun TraveledPart(
    style: Style?,
    drive: StateFlow<DriveState?>,
    /** The line of the route. Null while it is being measured. */
    measured: MeasuredLine?,
    computeDispatcher: CoroutineDispatcher,
) {
    val ahead = LocalRouteColor.current.toArgb()
    val casing = LocalRouteCasing.current.toArgb()
    val screen = LocalLifecycleOwner.current
    LaunchedEffect(style, ahead, casing) { style?.let { paintRoute(it, ahead, casing) } }
    LaunchedEffect(style, drive, measured, ahead, screen) {
        val loaded = style ?: return@LaunchedEffect
        val route = measured ?: return@LaunchedEffect
        val layer = loaded.getLayerAs<LineLayer>(ROUTE_LINE_LAYER) ?: return@LaunchedEffect
        val near = loaded.getSourceAs<GeoJsonSource>(NEAR_SOURCE) ?: return@LaunchedEffect
        // A new gradient makes the map color the whole line again, and most fixes do not move it.
        var painted: Float? = null
        screen.whileShown {
            drive.map { it?.remainingM }.distinctUntilChanged().collect { remaining ->
                val share = traveledShare(remaining, route.lengthMeters)
                if (share != painted) layer.setProperties(PropertyFactory.lineGradient(drivenUpTo(share, ahead)))
                painted = share
                val parts = withContext(computeDispatcher) { nearGeoJson(route, remaining) }
                near.setGeoJson(parts)
            }
        }
    }
}

/** Gray up to [share] of the line, and the color of the route after it. */
private fun drivenUpTo(
    share: Float,
    ahead: Int,
): Expression =
    Expression.step(
        Expression.lineProgress(),
        Expression.color(TraveledGray.toArgb()),
        Expression.stop(share, Expression.color(ahead)),
    )

private fun nearGeoJson(
    route: MeasuredLine,
    remainingMeters: Double?,
): FeatureCollection {
    val traveled = route.traveled(remainingMeters) ?: return FeatureCollection.fromFeatures(emptyList())
    val reach = max(route.lengthMeters * NEAR_SHARE, NEAR_MIN_M)
    val features =
        listOf(BEHIND to route.slice(traveled - reach, traveled), AHEAD to route.slice(traveled, traveled + reach))
            .filter { (_, points) -> points.size >= 2 }
            .map { (part, points) ->
                val geometry = LineString.fromLngLats(points.map { GeoPoint.fromLngLat(it.lng, it.lat) })
                Feature.fromGeometry(geometry).apply { addStringProperty(PART, part) }
            }
    return FeatureCollection.fromFeatures(features)
}

/** The share of the route behind the vehicle, from 0 to 1. Zero outside a trip. */
internal fun traveledShare(
    remainingMeters: Double?,
    lengthMeters: Double,
): Float {
    if (remainingMeters == null || !remainingMeters.isFinite() || !(lengthMeters > 0.0)) return 0f
    val share = (1.0 - remainingMeters / lengthMeters).coerceIn(0.0, 1.0)
    return Math.round(share * SHARE_STEPS) / SHARE_STEPS
}

/**
 * A line with the distance from its start to each of its points, to cut pieces out of it.
 *
 * The line drawn has fewer points than the route the core follows, and the points taken out
 * shorten some stretches more than others. So the distances come from the core, measured along
 * the full route: a distance the core reports lands on the same place here.
 */
internal class MeasuredLine(
    private val line: List<Point>,
    distances: List<Double>,
) {
    private val along: DoubleArray =
        if (distances.size == line.size && isRising(distances)) {
            distances.toDoubleArray()
        } else {
            // No usable distances: the line is measured as it is drawn.
            DoubleArray(line.size).also {
                for (index in 1 until line.size) it[index] = it[index - 1] + meters(line[index - 1], line[index])
            }
        }

    val lengthMeters: Double = along.lastOrNull() ?: 0.0

    /** How far along the line the vehicle is, or null outside a trip or on a line with no length. */
    fun traveled(remainingMeters: Double?): Double? {
        if (remainingMeters == null || !remainingMeters.isFinite()) return null
        if (!(lengthMeters > 0.0) || line.size < 2) return null
        return (lengthMeters - remainingMeters).coerceIn(0.0, lengthMeters)
    }

    /** The piece between two distances from the start, with its ends exactly on them. */
    fun slice(
        fromMeters: Double,
        toMeters: Double,
    ): List<Point> {
        val from = fromMeters.coerceIn(0.0, lengthMeters)
        val to = toMeters.coerceIn(0.0, lengthMeters)
        if (line.size < 2 || to <= from) return emptyList()
        val first = indexAfter(from)
        val last = indexAfter(to)
        return buildList(last - first + 2) {
            add(at(from, first))
            for (index in first until last) if (along[index] > from && along[index] < to) add(line[index])
            add(at(to, last))
        }
    }

    /** The first point at or past a distance, never the first point of the line. */
    private fun indexAfter(meters: Double): Int {
        val found = along.binarySearch(meters)
        val index = if (found >= 0) found else -found - 1
        return index.coerceIn(1, line.size - 1)
    }

    /** The place at a distance, between the point at [next] and the one before it. */
    private fun at(
        meters: Double,
        next: Int,
    ): Point {
        val before = line[next - 1]
        val after = line[next]
        val span = along[next] - along[next - 1]
        val share = if (span > 0.0) ((meters - along[next - 1]) / span).coerceIn(0.0, 1.0) else 0.0
        // The short way round, as the core goes: a stretch may cross the 180th meridian.
        val turn = wrapDegrees(after.lng - before.lng)
        return Point(before.lat + (after.lat - before.lat) * share, wrapDegrees(before.lng + turn * share))
    }
}

/** An angle in degrees brought into -180 to 180. */
private fun wrapDegrees(degrees: Double): Double {
    val wrapped = (degrees + HALF_TURN).mod(FULL_TURN) - HALF_TURN
    // 180 stays 180 and does not become -180.
    return if (wrapped == -HALF_TURN && degrees > 0.0) HALF_TURN else wrapped
}

private fun isRising(distances: List<Double>): Boolean {
    var last = 0.0
    for (distance in distances) {
        if (!distance.isFinite() || distance < last) return false
        last = distance
    }
    return true
}

private const val HALF_TURN = 180.0
private const val FULL_TURN = 360.0

private fun meters(
    from: Point,
    to: Point,
): Double {
    val lat = Math.toRadians(to.lat - from.lat)
    val lng = Math.toRadians(to.lng - from.lng)
    val half = sin(lat / 2).pow(2) + cos(Math.toRadians(from.lat)) * cos(Math.toRadians(to.lat)) * sin(lng / 2).pow(2)
    return 2 * EARTH_RADIUS_M * asin(sqrt(half))
}
