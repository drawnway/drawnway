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
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point as GeoPoint

private const val CAMERAS_SOURCE = "dw-cameras"
private const val SIGNALS_SOURCE = "dw-signals"
private const val SIGNALS_LAYER = "dw-signals-layer"
private const val RED_LIGHTS_SOURCE = "dw-red-lights"
private const val ZONES_SOURCE = "dw-zones"
private const val BUMPS_SOURCE = "dw-bumps"
private const val CROSSINGS_SOURCE = "dw-crossings"
private const val CAMERA_IMAGE = "dw-camera"
private const val SIGNAL_IMAGE = "dw-signal"
private const val RED_LIGHT_IMAGE = "dw-red-light"
private const val ZONE_IMAGE = "dw-zone"
private const val BUMP_IMAGE = "dw-bump"
private const val CROSSING_IMAGE = "dw-crossing"

/** Traffic lights are many: they show only once single streets can be told apart. */
private const val SIGNALS_FROM_ZOOM = 14.5f

/** A camera is the one mark a driver looks for: it stays a little larger than the lights around it. */
private const val CAMERA_SCALE = 1.1f

/**
 * How large a mark is drawn, by zoom. Full size is for the road being driven. With the whole route in view it would
 * hide the very line it stands on.
 */
private val SIZES = listOf(11f to 0.4f, 14f to 0.6f, 16.5f to 1f)

/** A camera matters from farther out, but not on a map of the whole city. */
private const val CAMERAS_FROM_ZOOM = 11f

/** Bumps are many, often one after another: like traffic lights, they need single streets told apart. */
private const val BUMPS_FROM_ZOOM = 14.5f

/** Draws the cameras, zone ends, traffic lights, bumps and level crossings of the route, and clears them with none. */
@Composable
internal fun RoadMarksLayer(
    style: Style?,
    marks: RoadMarks?,
    /** Without the traffic lights, which stand on the very place a junction is read at. */
    clear: Boolean,
) {
    val context = LocalContext.current
    LaunchedEffect(style, marks) {
        val loaded = style ?: return@LaunchedEffect
        if (loaded.getSource(CAMERAS_SOURCE) == null) {
            val image = { id: Int -> ContextCompat.getDrawable(context, id)?.toBitmap() }
            image(R.drawable.ic_map_camera)?.let { loaded.addImage(CAMERA_IMAGE, it) }
            image(R.drawable.ic_map_signal)?.let { loaded.addImage(SIGNAL_IMAGE, it) }
            image(R.drawable.ic_map_red_light)?.let { loaded.addImage(RED_LIGHT_IMAGE, it) }
            image(R.drawable.ic_map_zone)?.let { loaded.addImage(ZONE_IMAGE, it) }
            image(R.drawable.ic_map_bump)?.let { loaded.addImage(BUMP_IMAGE, it) }
            image(R.drawable.ic_map_crossing)?.let { loaded.addImage(CROSSING_IMAGE, it) }
            listOf(SIGNALS_SOURCE, BUMPS_SOURCE, CROSSINGS_SOURCE, ZONES_SOURCE, RED_LIGHTS_SOURCE, CAMERAS_SOURCE).forEach {
                loaded.addSource(GeoJsonSource(it))
            }
            loaded.addUnderProblems(symbols(SIGNALS_LAYER, SIGNALS_SOURCE, SIGNAL_IMAGE, SIGNALS_FROM_ZOOM))
            loaded.addUnderProblems(symbols("dw-bumps-layer", BUMPS_SOURCE, BUMP_IMAGE, BUMPS_FROM_ZOOM))
            loaded.addUnderProblems(symbols("dw-crossings-layer", CROSSINGS_SOURCE, CROSSING_IMAGE, CAMERAS_FROM_ZOOM))
            loaded.addUnderProblems(symbols("dw-zones-layer", ZONES_SOURCE, ZONE_IMAGE, CAMERAS_FROM_ZOOM, CAMERA_SCALE))
            loaded.addUnderProblems(symbols("dw-red-lights-layer", RED_LIGHTS_SOURCE, RED_LIGHT_IMAGE, CAMERAS_FROM_ZOOM, CAMERA_SCALE))
            loaded.addUnderProblems(symbols("dw-cameras-layer", CAMERAS_SOURCE, CAMERA_IMAGE, CAMERAS_FROM_ZOOM, CAMERA_SCALE))
        }
        val show: (String, List<Point>?) -> Unit = { source, points ->
            loaded.getSourceAs<GeoJsonSource>(source)?.setGeoJson(features(points.orEmpty()))
        }
        show(SIGNALS_SOURCE, marks?.signals)
        show(BUMPS_SOURCE, marks?.bumps)
        show(CROSSINGS_SOURCE, marks?.crossings)
        show(ZONES_SOURCE, marks?.zones)
        show(RED_LIGHTS_SOURCE, marks?.redLights)
        show(CAMERAS_SOURCE, marks?.cameras)
    }
    // After the effect above, which adds the layer once there is something to show.
    LaunchedEffect(style, marks, clear) {
        style?.getLayer(SIGNALS_LAYER)?.setProperties(PropertyFactory.visibility(if (clear) Property.NONE else Property.VISIBLE))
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
            PropertyFactory.iconSize(sizeBy(scale)),
            // Each one is a fact about the road: none gives way to another or to a street name.
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
        ).apply { minZoom = fromZoom }

private fun sizeBy(scale: Float): Expression =
    Expression.interpolate(
        Expression.linear(),
        Expression.zoom(),
        *SIZES.map { (zoom, size) -> Expression.stop(zoom, size * scale) }.toTypedArray(),
    )

private fun features(points: List<Point>): FeatureCollection =
    FeatureCollection.fromFeatures(points.map { Feature.fromGeometry(GeoPoint.fromLngLat(it.lng, it.lat)) })
