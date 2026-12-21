package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.toArgb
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

/** The exact piece around the vehicle, drawn over the route line with the same width. */
internal fun addNearLayer(
    style: Style,
    width: Float,
) {
    style.addSource(GeoJsonSource(NEAR_SOURCE))
    style.addLayer(
        LineLayer("dw-route-near-line", NEAR_SOURCE).withProperties(
            PropertyFactory.lineColor(
                Expression.match(
                    Expression.get(PART),
                    Expression.color(RouteGreen.toArgb()),
                    Expression.stop(BEHIND, Expression.color(TraveledGray.toArgb())),
                ),
            ),
            PropertyFactory.lineWidth(width),
            // Flat ends: a round one would reach past the cut and over the other color.
            PropertyFactory.lineCap(Property.LINE_CAP_BUTT),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ),
    )
}

/** Grays the part of the line already driven, so what is left stands out. */
@Composable
internal fun TraveledPart(
    style: Style?,
    drive: StateFlow<DriveState?>,
    line: List<Point>,
    lengthMeters: Double,
    computeDispatcher: CoroutineDispatcher,
) {
    val measured by produceState<MeasuredLine?>(null, line, lengthMeters, computeDispatcher) {
        value = withContext(computeDispatcher) { MeasuredLine(line, lengthMeters) }
    }
    LaunchedEffect(style, drive, measured) {
        val loaded = style ?: return@LaunchedEffect
        val route = measured ?: return@LaunchedEffect
        val layer = loaded.getLayerAs<LineLayer>(ROUTE_LINE_LAYER) ?: return@LaunchedEffect
        val near = loaded.getSourceAs<GeoJsonSource>(NEAR_SOURCE) ?: return@LaunchedEffect
        drive.map { it?.remainingM }.distinctUntilChanged().collect { remaining ->
            val share = traveledShare(remaining, lengthMeters)
            layer.setProperties(
                PropertyFactory.lineGradient(
                    Expression.step(
                        Expression.lineProgress(),
                        Expression.color(TraveledGray.toArgb()),
                        Expression.stop(share, Expression.color(RouteGreen.toArgb())),
                    ),
                ),
            )
            val parts = withContext(computeDispatcher) { nearGeoJson(route, remaining) }
            near.setGeoJson(parts)
        }
    }
}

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
 * The distances are scaled to [lengthMeters], the length the core measured, so a distance the
 * core reports lands on the same place here.
 */
internal class MeasuredLine(
    private val line: List<Point>,
    val lengthMeters: Double,
) {
    private val along = DoubleArray(line.size)

    init {
        for (index in 1 until line.size) along[index] = along[index - 1] + meters(line[index - 1], line[index])
        val measured = along.lastOrNull() ?: 0.0
        if (measured > 0.0 && lengthMeters > 0.0) {
            val scale = lengthMeters / measured
            for (index in along.indices) along[index] *= scale
        }
    }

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
        return Point(before.lat + (after.lat - before.lat) * share, before.lng + (after.lng - before.lng) * share)
    }
}

private fun meters(
    from: Point,
    to: Point,
): Double {
    val lat = Math.toRadians(to.lat - from.lat)
    val lng = Math.toRadians(to.lng - from.lng)
    val half = sin(lat / 2).pow(2) + cos(Math.toRadians(from.lat)) * cos(Math.toRadians(to.lat)) * sin(lng / 2).pow(2)
    return 2 * EARTH_RADIUS_M * asin(sqrt(half))
}
