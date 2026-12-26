package app.drawnway.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import app.drawnway.R
import app.drawnway.core.RouteProblem
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point as GeoPoint

private const val STRETCHES = "dw-problem-stretches"
private const val MARKS = "dw-problem-marks"
private const val IMAGE = "dw-problem"
private const val GAPS = "dw-problem-gaps"

/** On a way only looked at the exact stretch matters more than its marker, which would cover a short one. */
private const val SMALL_MARK = 0.6f

private const val DASH = 1f

/** Adds a layer under the marks of the problems, whichever comes first: a camera must not hide one. */
internal fun Style.addUnderProblems(layer: Layer) {
    if (getLayer(MARKS) == null) addLayer(layer) else addLayerBelow(layer, MARKS)
}

/**
 * The stretches a car cannot follow, dashed over the route line and as wide, on white, so that they differ by
 * more than color, each with a marker at its middle.
 */
@Composable
internal fun RouteProblemsLayer(
    style: Style?,
    problems: List<RouteProblem>,
    small: Boolean = false,
) {
    val context = LocalContext.current
    val color = MaterialTheme.colorScheme.error.toArgb()
    LaunchedEffect(style, problems, small, color) {
        val loaded = style ?: return@LaunchedEffect
        if (loaded.getSource(STRETCHES) == null) {
            // Nothing is added to the map before there is something to show on it.
            if (problems.isEmpty()) return@LaunchedEffect
            ContextCompat.getDrawable(context, R.drawable.ic_map_problem)?.toBitmap()?.let { loaded.addImage(IMAGE, it) }
            loaded.addSource(GeoJsonSource(STRETCHES))
            loaded.addSource(GeoJsonSource(MARKS))
            loaded.addUnderNames(
                LineLayer(GAPS, STRETCHES).withProperties(
                    PropertyFactory.lineWidth(routeWidth()),
                    PropertyFactory.lineColor(Color.White.toArgb()),
                ),
            )
            loaded.addUnderNames(
                LineLayer(STRETCHES, STRETCHES).withProperties(
                    PropertyFactory.lineWidth(routeWidth()),
                    PropertyFactory.lineDasharray(arrayOf(DASH, DASH)),
                ),
            )
            loaded.addLayer(
                SymbolLayer(MARKS, MARKS).withProperties(
                    PropertyFactory.iconImage(IMAGE),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                ),
            )
        }
        loaded.getLayer(STRETCHES)?.setProperties(PropertyFactory.lineColor(color))
        loaded.getLayer(MARKS)?.setProperties(PropertyFactory.iconSize(if (small) SMALL_MARK else 1f))
        val lines =
            problems.map { problem ->
                Feature.fromGeometry(LineString.fromLngLats(problem.stretch.map { GeoPoint.fromLngLat(it.lng, it.lat) }))
            }
        val marks = problems.map { Feature.fromGeometry(GeoPoint.fromLngLat(it.at.lng, it.at.lat)) }
        loaded.getSourceAs<GeoJsonSource>(STRETCHES)?.setGeoJson(FeatureCollection.fromFeatures(lines))
        loaded.getSourceAs<GeoJsonSource>(MARKS)?.setGeoJson(FeatureCollection.fromFeatures(marks))
    }
}
