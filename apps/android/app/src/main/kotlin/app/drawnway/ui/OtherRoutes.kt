package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.toArgb
import app.drawnway.core.Point
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.PropertyValue
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point as GeoPoint

private const val SOURCE = "dw-other-routes"
private const val BLOCKED_SOURCE = "dw-blocked-routes"
private const val CASING = "dw-route-casing"

/** Thinner than the route selected, so the two differ by more than color. */
private const val WIDTH = 4f
private const val OPACITY = 0.8f

/** A dash and the gap after it, in widths of the line. */
private val DASHES = arrayOf(1.5f, 1.5f)

/** Under the route selected, muted: the [others] offered, and the [blocked] ones in dashes. */
@Composable
internal fun OtherRoutes(
    style: Style?,
    others: List<List<Point>>,
    blocked: List<List<Point>>,
) {
    LaunchedEffect(style, blocked) { style?.showMuted(BLOCKED_SOURCE, blocked, PropertyFactory.lineDasharray(DASHES)) }
    LaunchedEffect(style, others) { style?.showMuted(SOURCE, others, PropertyFactory.lineCap(Property.LINE_CAP_ROUND)) }
}

private fun Style.showMuted(
    id: String,
    lines: List<List<Point>>,
    look: PropertyValue<*>,
) {
    val source =
        getSourceAs<GeoJsonSource>(id) ?: GeoJsonSource(id).also {
            addSource(it)
            val layer =
                LineLayer("$id-line", id).withProperties(
                    PropertyFactory.lineColor(TraveledGray.toArgb()),
                    PropertyFactory.lineWidth(WIDTH),
                    PropertyFactory.lineOpacity(OPACITY),
                    PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    look,
                )
            addLayerBelow(layer, CASING)
        }
    val features =
        lines.filter { it.size > 1 }.map { line ->
            Feature.fromGeometry(LineString.fromLngLats(line.map { GeoPoint.fromLngLat(it.lng, it.lat) }))
        }
    source.setGeoJson(FeatureCollection.fromFeatures(features))
}
