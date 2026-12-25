package app.drawnway.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.drawnway.BuildConfig
import app.drawnway.R
import app.drawnway.core.Point
import org.maplibre.android.camera.CameraUpdate
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style

private const val CLOSE_VIEW = 16.0
private const val ROOM_AROUND_M = 80.0

/** What is drawn on the map while a place is added. */
internal data class RefusedDrawing(
    /** The areas already kept, and the one being drawn once it has three corners. */
    val areas: List<List<Point>> = emptyList(),
    val path: List<Point> = emptyList(),
    val dots: List<Point> = emptyList(),
)

/** The map under a place being added. A tap gives its point, and the middle is marked for who cannot tap a place exactly. */
@Composable
internal fun RefusedMap(
    drawing: RefusedDrawing,
    /** What to show, all of it in view. With nothing, what the map of the app showed last. */
    focus: List<Point>,
    onTap: (Point) -> Unit,
    onMap: (MapLibreMap) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    PlainMap(
        focus = focus,
        drawn = drawing to colors,
        draw = { style ->
            showAreas(style, "dw-add-area", drawing.areas, colors.onSurface)
            showPath(style, "dw-add-path", drawing.path, colors.onSurface)
            showDots(style, "dw-add-dots", drawing.dots, colors.surface, colors.onSurface)
        },
        onTap = onTap,
        onMap = onMap,
        modifier = modifier,
    ) { MiddleMark(Modifier.align(Alignment.Center)) }
}

/** A map seen from above, north up, with what [draw] puts on it, drawn again when [drawn] changes. */
@Composable
internal fun PlainMap(
    /** What to show, all of it in view. With nothing, what the map of the app showed last. */
    focus: List<Point>,
    drawn: Any,
    draw: (Style) -> Unit,
    onTap: (Point) -> Unit,
    modifier: Modifier = Modifier,
    onMap: (MapLibreMap) -> Unit = {},
    over: @Composable BoxScope.() -> Unit = {},
) {
    val context = LocalContext.current
    val mapView = rememberMapView(context)
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    val style =
        rememberPlainStyle(mapView) {
            map = it
            onMap(it)
        }
    // The style is loaded again at dusk and dawn, which must not take the driver elsewhere.
    var placed by remember(map, focus) { mutableStateOf(false) }
    LaunchedEffect(map, style != null, focus) {
        val ready = map?.takeIf { style != null && !placed } ?: return@LaunchedEffect
        placed = true
        // Waiting for the GPS would show the whole world first, for as long as the driver is indoors.
        val view = if (focus.isEmpty()) context.viewLeft()?.let(::viewFrom) else viewOf(focus)
        view?.let(ready::moveCamera)
    }
    val drawing by rememberUpdatedState(draw)
    LaunchedEffect(style, drawn) { style?.let(drawing) }
    MapTaps(map, onTap)
    Box(modifier) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
        over()
        ZoomButtons(map)
        if (style?.sources?.isNotEmpty() == true) MapCredit(map, Modifier.align(Alignment.BottomEnd))
    }
}

private fun viewFrom(seen: SeenFrom): CameraUpdate = CameraUpdateFactory.newLatLngZoom(LatLng(seen.lat, seen.lng), seen.zoom)

/** One point from close by, or several with some room around them. */
private fun viewOf(points: List<Point>): CameraUpdate {
    points.singleOrNull()?.let { return CameraUpdateFactory.newLatLngZoom(LatLng(it.lat, it.lng), CLOSE_VIEW) }
    val box = boxAround(points, ROOM_AROUND_M)
    return CameraUpdateFactory.newLatLngBounds(LatLngBounds.from(box.north, box.east, box.south, box.west), 0)
}

/** Loads the style of the time of day on a map seen from above, north up. Null until it is there. */
@Composable
private fun rememberPlainStyle(
    mapView: MapView,
    onMap: (MapLibreMap) -> Unit,
): Style? {
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var styled by remember { mutableStateOf<Pair<String, Style>?>(null) }
    val styleUrl = if (LocalDarkTheme.current) BuildConfig.MAP_STYLE_NIGHT else BuildConfig.MAP_STYLE_DAY
    val told by rememberUpdatedState(onMap)
    LaunchedEffect(mapView) {
        mapView.getMapAsync { ready ->
            ready.uiSettings.isCompassEnabled = false
            ready.uiSettings.isRotateGesturesEnabled = false
            ready.uiSettings.isTiltGesturesEnabled = false
            ready.setMaxZoomPreference(CLOSEST_ZOOM)
            map = ready
            told(ready)
        }
    }
    LaunchedEffect(map, styleUrl) {
        val ready = map ?: return@LaunchedEffect
        styled = null
        val loaded = loadDrivingStyle(styleUrl) { uri -> ready.awaitStyle(mapView, uri) } ?: return@LaunchedEffect
        styled = styleUrl to loaded
    }
    return styled?.takeIf { it.first == styleUrl }?.second
}

@Composable
private fun MapTaps(
    map: MapLibreMap?,
    onTap: (Point) -> Unit,
) {
    val tapped by rememberUpdatedState(onTap)
    DisposableEffect(map) {
        val tap =
            MapLibreMap.OnMapClickListener { at ->
                tapped(Point(at.latitude, at.longitude))
                true
            }
        map?.addOnMapClickListener(tap)
        onDispose { map?.removeOnMapClickListener(tap) }
    }
}

/** The point in the middle of [map], for the button that adds there. */
internal fun middleOf(map: MapLibreMap?): Point? = map?.cameraPosition?.target?.let { Point(it.latitude, it.longitude) }

@Composable
private fun MiddleMark(modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.onSurface
    Canvas(modifier.size(24.dp)) {
        val width = 2.dp.toPx()
        drawLine(color, center.copy(x = 0f), center.copy(x = size.width), width)
        drawLine(color, center.copy(y = 0f), center.copy(y = size.height), width)
    }
}

/** Zoom for who cannot pinch. */
@Composable
private fun BoxScope.ZoomButtons(map: MapLibreMap?) {
    val zoomIn = stringResource(R.string.draw_zoom_in)
    val zoomOut = stringResource(R.string.draw_zoom_out)
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier =
            Modifier
                .align(Alignment.TopEnd)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(mapInsets(LocalPanelBeside.current)))
                .padding(12.dp),
    ) {
        FilledTonalIconButton(
            onClick = { map?.animateCamera(CameraUpdateFactory.zoomIn()) },
            modifier = Modifier.size(48.dp).semantics { contentDescription = zoomIn },
        ) { Text("+", style = MaterialTheme.typography.titleLarge) }
        FilledTonalIconButton(
            onClick = { map?.animateCamera(CameraUpdateFactory.zoomOut()) },
            modifier = Modifier.size(48.dp).semantics { contentDescription = zoomOut },
        ) { Text("−", style = MaterialTheme.typography.titleLarge) }
    }
}
