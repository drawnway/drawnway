package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.toArgb
import app.drawnway.core.Point
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point as GeoPoint

private const val SOURCE = "dw-other-routes"
private const val LAYER = "dw-other-routes-line"
private const val CASING = "dw-route-casing"

/** Thinner than the route selected, so the two differ by more than color. */
private const val WIDTH = 4f
private const val OPACITY = 0.8f

/** The routes offered and not selected, muted and under the one that is. */
@Composable
internal fun OtherRoutes(
    style: Style?,
    lines: List<List<Point>>,
) {
    LaunchedEffect(style, lines) {
        val loaded = style ?: return@LaunchedEffect
        val source =
            loaded.getSourceAs<GeoJsonSource>(SOURCE) ?: GeoJsonSource(SOURCE).also {
                loaded.addSource(it)
                val layer =
                    LineLayer(LAYER, SOURCE).withProperties(
                        PropertyFactory.lineColor(TraveledGray.toArgb()),
                        PropertyFactory.lineWidth(WIDTH),
                        PropertyFactory.lineOpacity(OPACITY),
                        PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
                        PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
                    )
                loaded.addLayerBelow(layer, CASING)
            }
        val features =
            lines.filter { it.size > 1 }.map { line ->
                Feature.fromGeometry(LineString.fromLngLats(line.map { GeoPoint.fromLngLat(it.lng, it.lat) }))
            }
        source.setGeoJson(FeatureCollection.fromFeatures(features))
    }
}
