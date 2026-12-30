package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import app.drawnway.core.Point
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point as GeoPoint

private const val ROUTE_SOURCE = "dw-route"
internal const val ROUTE_LINE_LAYER = "dw-route-line"
internal const val ROUTE_CASING_LAYER = "dw-route-casing"

/** How wide the route is drawn at a zoom, in dp: the line, and the casing with the line in it. */
private class RouteWidth(
    val zoom: Float,
    val line: Float,
    val casing: Float,
)

private const val BESIDE_ROUTE = 4f

/** Wide where the driver looks at the next corner, thin where the whole route is in view. */
private val WIDTHS =
    listOf(
        RouteWidth(zoom = 12f, line = 5f, casing = 8f),
        RouteWidth(zoom = 15f, line = 9f, casing = 13f),
        RouteWidth(zoom = 17f, line = 13f, casing = 18f),
        RouteWidth(zoom = 19f, line = 18f, casing = 24f),
    )

internal fun routeWidth(): Expression = byZoom { it.line }

internal fun routeCasingWidth(): Expression = byZoom { it.casing }

/** Wide enough to be seen on both sides of the route. */
internal fun besideRouteWidth(): Expression = byZoom { it.casing + BESIDE_ROUTE }

private fun byZoom(width: (RouteWidth) -> Float): Expression {
    val stops = WIDTHS.map { Expression.stop(it.zoom, width(it)) }.toTypedArray()
    return Expression.interpolate(Expression.linear(), Expression.zoom(), *stops)
}

/** Puts a line over the roads and under the arrows and names of the map, which stay readable on it. */
internal fun Style.addUnderNames(layer: Layer) {
    val lowest = layers.firstOrNull { it is SymbolLayer }?.id
    if (lowest == null) addLayer(layer) else addLayerBelow(layer, lowest)
}

/** The route and its casing, with no color yet: [TraveledPart] gives it. */
internal fun addRouteLine(style: Style) {
    // Line metrics let the line be colored by how far along it a point is.
    style.addSource(GeoJsonSource(ROUTE_SOURCE, GeoJsonOptions().withLineMetrics(true)))
    style.addUnderNames(
        LineLayer(ROUTE_CASING_LAYER, ROUTE_SOURCE).withProperties(
            PropertyFactory.lineWidth(routeCasingWidth()),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ),
    )
    style.addUnderNames(
        LineLayer(ROUTE_LINE_LAYER, ROUTE_SOURCE).withProperties(
            PropertyFactory.lineWidth(routeWidth()),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ),
    )
}

/** Draws the route on the style once the line is ready, off the main thread. */
@Composable
internal fun RouteLine(
    style: Style?,
    line: List<Point>,
    computeDispatcher: CoroutineDispatcher,
) {
    val geoJson by produceState<FeatureCollection?>(null, line, computeDispatcher) {
        value = withContext(computeDispatcher) { routeGeoJson(line) }
    }
    LaunchedEffect(style, geoJson) {
        val loaded = style ?: return@LaunchedEffect
        val ready = geoJson ?: return@LaunchedEffect
        loaded.getSourceAs<GeoJsonSource>(ROUTE_SOURCE)?.setGeoJson(ready)
    }
}

/** The line as one GeoJSON feature, or an empty collection while there is no line to draw. */
private fun routeGeoJson(line: List<Point>): FeatureCollection {
    if (line.size < 2) return FeatureCollection.fromFeatures(emptyList())
    val points = ArrayList<GeoPoint>(line.size)
    for (point in line) points.add(GeoPoint.fromLngLat(point.lng, point.lat))
    return FeatureCollection.fromFeature(Feature.fromGeometry(LineString.fromLngLats(points)))
}
