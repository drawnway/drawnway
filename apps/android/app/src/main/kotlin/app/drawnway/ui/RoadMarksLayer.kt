package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import app.drawnway.R
import app.drawnway.core.Point
import app.drawnway.core.RoadMarks
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point as GeoPoint

private const val CAMERAS_SOURCE = "dw-cameras"
private const val SIGNALS_SOURCE = "dw-signals"
private const val CAMERA_IMAGE = "dw-camera"
private const val SIGNAL_IMAGE = "dw-signal"

/** Traffic lights are many: they show only once single streets can be told apart. */
private const val SIGNALS_FROM_ZOOM = 14.5f

/** A camera is the one mark a driver looks for: it is drawn larger than the lights around it. */
private const val CAMERA_SCALE = 1.35f

/** A camera matters from farther out, but not on a map of the whole city. */
private const val CAMERAS_FROM_ZOOM = 11f

/** Draws the speed cameras and traffic lights beside the route, and clears them with none. */
@Composable
internal fun RoadMarksLayer(
    style: Style?,
    marks: RoadMarks?,
) {
    val context = LocalContext.current
    LaunchedEffect(style, marks) {
        val loaded = style ?: return@LaunchedEffect
        if (loaded.getSource(CAMERAS_SOURCE) == null) {
            val image = { id: Int -> ContextCompat.getDrawable(context, id)?.toBitmap() }
            image(R.drawable.ic_map_camera)?.let { loaded.addImage(CAMERA_IMAGE, it) }
            image(R.drawable.ic_map_signal)?.let { loaded.addImage(SIGNAL_IMAGE, it) }
            loaded.addSource(GeoJsonSource(SIGNALS_SOURCE))
            loaded.addSource(GeoJsonSource(CAMERAS_SOURCE))
            loaded.addLayer(symbols("dw-signals-layer", SIGNALS_SOURCE, SIGNAL_IMAGE, SIGNALS_FROM_ZOOM))
            loaded.addLayer(symbols("dw-cameras-layer", CAMERAS_SOURCE, CAMERA_IMAGE, CAMERAS_FROM_ZOOM, CAMERA_SCALE))
        }
        loaded.getSourceAs<GeoJsonSource>(SIGNALS_SOURCE)?.setGeoJson(features(marks?.signals.orEmpty()))
        loaded.getSourceAs<GeoJsonSource>(CAMERAS_SOURCE)?.setGeoJson(features(marks?.cameras.orEmpty()))
    }
}

private fun symbols(
    id: String,
    source: String,
    image: String,
    fromZoom: Float,
    scale: Float = 1f,
): SymbolLayer =
    SymbolLayer(id, source)
        .withProperties(
            PropertyFactory.iconImage(image),
            PropertyFactory.iconSize(scale),
            // Each one is a fact about the road: none gives way to another or to a street name.
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
        ).apply { minZoom = fromZoom }

private fun features(points: List<Point>): FeatureCollection =
    FeatureCollection.fromFeatures(points.map { Feature.fromGeometry(GeoPoint.fromLngLat(it.lng, it.lat)) })
