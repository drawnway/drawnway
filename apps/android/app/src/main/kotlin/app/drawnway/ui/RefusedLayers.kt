package app.drawnway.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import app.drawnway.core.Point
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point as GeoPoint
import org.maplibre.geojson.Polygon as GeoPolygon

private const val TINT = 0.25f
private const val EDGE_WIDTH = 2f
private const val PATH_WIDTH = 7f
private const val DOT_RADIUS = 7f
private const val DOT_EDGE = 3f
private const val DASH = 2f

/** Areas as a light tint with an edge, under the route so that they do not compete with it. */
internal fun showAreas(
    style: Style,
    id: String,
    areas: List<List<Point>>,
    edge: Color,
    tint: Color = TraveledGray,
) {
    val edgeId = "$id-edge"
    if (style.getSource(id) == null) {
        // Nothing is added to the map before there is something to show on it.
        if (areas.isEmpty()) return
        style.addSource(GeoJsonSource(id))
        style.addUnderRoute(
            FillLayer(id, id).withProperties(
                PropertyFactory.fillColor(tint.toArgb()),
                PropertyFactory.fillOpacity(TINT),
            ),
        )
        style.addUnderRoute(
            LineLayer(edgeId, id).withProperties(
                PropertyFactory.lineColor(edge.toArgb()),
                PropertyFactory.lineWidth(EDGE_WIDTH),
            ),
        )
    }
    val shapes =
        areas.filter { it.size > 2 }.map { corners ->
            val ring = (corners + corners.first()).map(::geo)
            Feature.fromGeometry(GeoPolygon.fromLngLats(listOf(ring)))
        }
    style.getSourceAs<GeoJsonSource>(id)?.setGeoJson(FeatureCollection.fromFeatures(shapes))
}

/** A dashed line: the part of a street chosen, or the sides of an area not closed yet. */
internal fun showPath(
    style: Style,
    id: String,
    path: List<Point>,
    color: Color,
) {
    if (style.getSource(id) == null) {
        style.addSource(GeoJsonSource(id))
        style.addUnderNames(
            LineLayer(id, id).withProperties(
                PropertyFactory.lineColor(color.toArgb()),
                PropertyFactory.lineWidth(PATH_WIDTH),
                PropertyFactory.lineDasharray(arrayOf(DASH, 1f)),
            ),
        )
    }
    val lines = if (path.size < 2) emptyList() else listOf(Feature.fromGeometry(LineString.fromLngLats(path.map(::geo))))
    style.getSourceAs<GeoJsonSource>(id)?.setGeoJson(FeatureCollection.fromFeatures(lines))
}

/** The corners of an area, or the marks of a part. */
internal fun showDots(
    style: Style,
    id: String,
    dots: List<Point>,
    fill: Color,
    edge: Color,
) {
    if (style.getSource(id) == null) {
        style.addSource(GeoJsonSource(id))
        style.addLayer(
            CircleLayer(id, id).withProperties(
                PropertyFactory.circleRadius(DOT_RADIUS),
                PropertyFactory.circleColor(fill.toArgb()),
                PropertyFactory.circleStrokeColor(edge.toArgb()),
                PropertyFactory.circleStrokeWidth(DOT_EDGE),
            ),
        )
    }
    val features = dots.map { Feature.fromGeometry(geo(it)) }
    style.getSourceAs<GeoJsonSource>(id)?.setGeoJson(FeatureCollection.fromFeatures(features))
}

private fun geo(point: Point): GeoPoint = GeoPoint.fromLngLat(point.lng, point.lat)

internal fun Style.addUnderRoute(layer: Layer) {
    if (getLayer(ROUTE_CASING_LAYER) == null) addUnderNames(layer) else addLayerBelow(layer, ROUTE_CASING_LAYER)
}
