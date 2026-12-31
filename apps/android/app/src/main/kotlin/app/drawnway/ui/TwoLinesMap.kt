package app.drawnway.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import app.drawnway.BuildConfig
import app.drawnway.core.Point
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.android.geometry.LatLng as MapLatLng
import org.maplibre.geojson.Point as GeoPoint

// Blue and orange stay apart for colour blind drivers, and width and dashes tell them apart too.
internal val FirstLineColor = Color(0xFF0072B2)
internal val SecondLineColor = Color(0xFFE69F00)

// The dashes alone are lost on the main roads of the map, which are orange too.
internal val SecondLineBed = Color(0xFF0F172A)
private const val FIRST_SOURCE = "dw-two-first"
private const val SECOND_SOURCE = "dw-two-second"
private const val FIRST_WIDTH = 9f
private const val SECOND_WIDTH = 4f
private const val SECOND_BED = "dw-two-second-bed"
private const val SECOND_BED_WIDTH = 7f
private const val MARK_SOURCE = "two-lines-mark"
private const val MARK_RADIUS = 8f
private const val MARK_EDGE = 4f
private val DASHES = arrayOf(1.5f, 1.5f)

/** Two lines on one map: the first wide and whole, the second thin and dashed over it. */
@Composable
internal fun TwoLinesMap(
    first: List<Point>,
    second: List<Point>,
    modifier: Modifier = Modifier,
    /** What the map opens on. */
    frame: List<Point> = first + second,
    /** A place to show on the lines. */
    mark: Point? = null,
    onTap: (Point) -> Unit = {},
) {
    val context = LocalContext.current
    val mapView = rememberMapView(context)
    val styleUrl = if (LocalDarkTheme.current) BuildConfig.MAP_STYLE_NIGHT else BuildConfig.MAP_STYLE_DAY
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    val tapped by rememberUpdatedState(onTap)
    val all by rememberUpdatedState(frame)
    LaunchedEffect(mapView) {
        mapView.getMapAsync { ready ->
            ready.uiSettings.isRotateGesturesEnabled = false
            ready.uiSettings.isTiltGesturesEnabled = false
            ready.addOnMapClickListener { at ->
                tapped(at.toPoint())
                true
            }
            map = ready
        }
    }
    var framed by remember(map) { mutableStateOf(false) }
    val style =
        rememberDrivingStyle(map, mapView, styleUrl) { loaded ->
            addTwoLines(loaded)
            // The style may be read again later, and the driver may have moved the map by then.
            if (!framed) mapView.post { map?.showWhole(all) } // The view has its size only once it is laid out.
            framed = true
        }
    LaunchedEffect(style, first, second) {
        val loaded = style ?: return@LaunchedEffect
        loaded.draw(FIRST_SOURCE, first)
        loaded.draw(SECOND_SOURCE, second)
    }
    LaunchedEffect(style, mark) {
        val at = mark?.let { listOf(Feature.fromGeometry(GeoPoint.fromLngLat(it.lng, it.lat))) }.orEmpty()
        style?.getSourceAs<GeoJsonSource>(MARK_SOURCE)?.setGeoJson(FeatureCollection.fromFeatures(at))
    }
    Box(modifier) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
        if (style != null) MapCredit(map, Modifier.align(Alignment.BottomEnd))
    }
}

private fun MapLatLng.toPoint() = Point(latitude, longitude)

private fun addTwoLines(style: Style) {
    style.addSource(GeoJsonSource(FIRST_SOURCE))
    style.addSource(GeoJsonSource(SECOND_SOURCE))
    style.addSource(GeoJsonSource(MARK_SOURCE))
    val bed =
        LineLayer(SECOND_BED, SECOND_SOURCE).withProperties(
            PropertyFactory.lineColor(SecondLineBed.toArgb()),
            PropertyFactory.lineWidth(SECOND_BED_WIDTH),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        )
    val first =
        LineLayer(FIRST_SOURCE, FIRST_SOURCE).withProperties(
            PropertyFactory.lineColor(FirstLineColor.toArgb()),
            PropertyFactory.lineWidth(FIRST_WIDTH),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        )
    val second =
        LineLayer(SECOND_SOURCE, SECOND_SOURCE).withProperties(
            PropertyFactory.lineColor(SecondLineColor.toArgb()),
            PropertyFactory.lineWidth(SECOND_WIDTH),
            PropertyFactory.lineDasharray(DASHES),
        )
    // Under the first line, which stays whole where both take the same road.
    style.addUnderNames(bed)
    style.addUnderNames(first)
    style.addUnderNames(second)
    style.addLayer(
        CircleLayer(MARK_SOURCE, MARK_SOURCE).withProperties(
            PropertyFactory.circleColor(Color.White.toArgb()),
            PropertyFactory.circleRadius(MARK_RADIUS),
            PropertyFactory.circleStrokeColor(FirstLineColor.toArgb()),
            PropertyFactory.circleStrokeWidth(MARK_EDGE),
        ),
    )
}

private fun Style.draw(
    source: String,
    line: List<Point>,
) {
    val drawn = getSourceAs<GeoJsonSource>(source) ?: return
    if (line.size < 2) {
        drawn.setGeoJson(FeatureCollection.fromFeatures(emptyList()))
    } else {
        drawn.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(line.map { GeoPoint.fromLngLat(it.lng, it.lat) })))
    }
}
