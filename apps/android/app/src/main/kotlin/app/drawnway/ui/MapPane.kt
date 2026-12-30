package app.drawnway.ui

import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.R
import app.drawnway.VehicleLook
import app.drawnway.core.DriveState
import app.drawnway.core.MapArea
import app.drawnway.core.Point
import app.drawnway.core.RoadMarks
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.AttributionDialogManager
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point as GeoPoint

/** How far down the map the middle of the vehicle is while driving: more road ahead than behind. */
internal const val VEHICLE_HEIGHT_FRACTION = 0.75f
internal val VEHICLE_SIZE = 64.dp

/**
 * The map with the route line and the vehicle. It draws what it is given and decides nothing.
 *
 * While driving the vehicle is not a marker on the map: it is drawn over it at a fixed point,
 * always heading up, and the map slides and turns underneath. A marker on the map would turn
 * at once while the camera is still catching up, and look like it is skidding.
 *
 * [drive] is collected here, not read by the caller, so a position every second moves the
 * camera and recomposes nothing. [computeDispatcher] runs the work on the route, which can
 * hold tens of thousands of points.
 */
@Composable
internal fun MapPane(
    styleUrl: String,
    line: List<Point>,
    along: List<Double>,
    drive: StateFlow<DriveState?>,
    /** The vehicle is not seen for a while: a map moved by hand stays so until it is again. */
    blind: Boolean,
    look: VehicleLook,
    modifier: Modifier = Modifier,
    /** Told the part of the map on screen each time the map comes to rest. */
    onArea: (MapArea) -> Unit = {},
    /** The named places of the route file, drawn as dots. */
    places: List<Point> = emptyList(),
    /** A place to bring into view, and what a long press on the map does. */
    place: PlaceTarget = PlaceTarget(),
    /** The speed cameras and traffic lights beside the route. */
    marks: RoadMarks? = null,
    /** Where the picture of a hard junction ahead is written. Null when none is wanted. */
    junction: JunctionState? = null,
    /** Draw less to use less battery: fewer frames and a flat map. */
    saving: Boolean = false,
    follow: FollowChoice = FollowChoice(),
    computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    /** How much of the map's width, from its start edge, is under the banner during a trip. */
    coveredStart: Dp = 0.dp,
    /** The same outside a trip, for a route framed beside a card over the map. */
    framedStart: Dp = 0.dp,
    /** The name of the road under the vehicle is shown while following it. */
    roadName: Boolean = false,
    /** The map is drawn from the device, which it says beside its credit. */
    onDevice: Boolean = false,
    /** What of its lower edge is beneath something else. */
    covered: Dp = 0.dp,
    /** What the screen of a car draws over the other edges, with a route framed or followed. */
    under: UnderEdges = UnderEdges(),
) {
    val context = LocalContext.current
    val mapView = rememberMapView(context)

    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    // A style with map tiles shows other people's data, and says whose it is.
    var credited by remember { mutableStateOf(false) }
    LaunchedEffect(mapView) {
        mapView.getMapAsync { ready ->
            // The map turns with the vehicle while driving, and the banner owns the top edge.
            ready.uiSettings.isCompassEnabled = false
            // The credit of the map is the text in the corner. The library asks for no logo.
            ready.uiSettings.isLogoEnabled = false
            ready.setMaxZoomPreference(CLOSEST_ZOOM)
            map = ready
        }
    }

    val style =
        rememberDrivingStyle(map, mapView, styleUrl) { loaded ->
            credited = loaded.sources.isNotEmpty()
            addRouteLayers(loaded)
        }

    var sizePx by remember { mutableStateOf(IntSize.Zero) }
    val measured by produceState<MeasuredLine?>(null, line, along, computeDispatcher) {
        value = withContext(computeDispatcher) { MeasuredLine(line, along) }
    }
    ReportArea(map, sizePx, onArea)
    RouteLine(style, line, computeDispatcher)
    TraveledPart(style, drive, measured, computeDispatcher)
    JunctionQuery(style, drive, line to along, junction, computeDispatcher)
    Places(map, style, Marked(places, marks, clear = junction?.view != null && junction.closeUp), place, drive)
    Buildings(style, drive, follow.buildings && !follow.flat, saving)

    // Following starts with the first position, so the route stays framed until then. Reading
    // the flow through a derived state recomposes only when the answer changes, not every fix.
    val driveState = drive.collectAsStateWithLifecycle()
    val underway by remember(driveState) { derivedStateOf { driveState.value != null } }
    val hand = rememberHandHeld(map, underway, blind)
    val following = underway && !hand.moved
    LaunchedEffect(mapView, saving, following) { mapView.setMaximumFps(frameCap(saving, following)) }
    FitRoute(map, style, place.area.ifEmpty { line }, underway, place.focus, sizePx, framedStart, under, computeDispatcher)
    val frame = followFrame(sizePx, coveredStart, under.bottom, roadName)

    // North at the top is a view from straight above: on a tilted map the road is drawn flatter
    // than its heading, and a vehicle turned to the heading would point off the road.
    FollowCamera(
        map.takeIf { style != null && !hand.moved },
        drive,
        frame,
        follow.copy(flat = saving || follow.northUp || follow.flat),
        junction,
    )

    Box(modifier.onSizeChanged { sizePx = it }) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
        if (following) RoadNamePill(rememberRoadName(style, drive, roadName, computeDispatcher), frame, sizePx, vehiclePx())
        if (credited) MapCredit(map, Modifier.align(Alignment.BottomEnd).clearOf(under, covered), onDevice)

        if (underway && hand.moved) {
            VehicleOnMap(style, drive, look, vehiclePx())
            FollowAgain(hand::letGo, Modifier.align(Alignment.BottomEnd).padding(bottom = covered))
        }
        if (following) {
            Vehicle(drive, look, turns = follow.northUp, Modifier.align(BiasAbsoluteAlignment(frame.vehicleBias, frame.vehicleDrop)))
        }
    }
}

@Composable
private fun vehiclePx(): Int = with(LocalDensity.current) { VEHICLE_SIZE.roundToPx() }

/** Where the camera looks and the vehicle stands while following, on a map of this size. */
@Composable
private fun followFrame(
    size: IntSize,
    coveredStart: Dp,
    below: Dp,
    roadName: Boolean,
): CameraFrame {
    val density = LocalDensity.current
    // Beside the panel the map reaches the bottom of the window, where the system draws.
    val underSystem = if (LocalPanelBeside.current) WindowInsets.safeDrawing.getBottom(density) else 0
    return cameraFrame(
        size = size,
        vehiclePx = vehiclePx(),
        heightFraction = VEHICLE_HEIGHT_FRACTION,
        coveredPx = with(density) { coveredStart.roundToPx() },
        fromRight = LocalLayoutDirection.current == LayoutDirection.Rtl,
        belowPx = underSystem + with(density) { below.roundToPx() } + if (roadName) density.roomForName() else 0,
    )
}

/** The vehicle, drawn over the map. With north at the top the map does not turn, so the vehicle [turns]. */
@Composable
private fun Vehicle(
    drive: StateFlow<DriveState?>,
    look: VehicleLook,
    turns: Boolean,
    modifier: Modifier = Modifier,
) {
    // Read where it is drawn, so a new position turns the picture without building the screen again.
    val heading = remember(drive) { drive.map { headingOf(it) } }.collectAsStateWithLifecycle(0f)
    val picture = rememberVehicleBitmap(look, vehiclePx()) ?: return
    Image(
        bitmap = picture,
        contentDescription = null,
        modifier = modifier.size(VEHICLE_SIZE).graphicsLayer { rotationZ = if (turns) heading.value else 0f },
    )
}

/**
 * Who the map data is from, always readable over the map. A touch lists every source of the
 * style with its link, in the library's own dialog, from a target large enough for a finger.
 */
@Composable
internal fun MapCredit(
    map: MapLibreMap?,
    modifier: Modifier = Modifier,
    /** The map is drawn from the device and not from the network. */
    onDevice: Boolean = false,
) {
    // Beside the panel the map reaches the bottom of the window, where the system draws.
    val bottom = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)
    val placed = if (LocalPanelBeside.current) modifier.windowInsetsPadding(bottom) else modifier
    val view = LocalView.current
    val sources = remember(map, view) { map?.let { AttributionDialogManager(view.context, it) } }
    // The dialog belongs to the screen it was opened on, and goes with it.
    DisposableEffect(sources) { onDispose { sources?.onStop() } }
    Box(
        contentAlignment = Alignment.BottomEnd,
        modifier =
            placed
                .sizeIn(minWidth = CREDIT_TARGET, minHeight = CREDIT_TARGET)
                .clickable(enabled = sources != null, onClickLabel = stringResource(R.string.map_sources), role = Role.Button) {
                    sources?.onClick(view)
                },
    ) {
        Text(
            listOfNotNull(stringResource(R.string.map_on_device).takeIf { onDevice }, stringResource(R.string.map_credit))
                .joinToString(" · "),
            style = MaterialTheme.typography.labelSmall,
            color = Navy,
            modifier =
                Modifier
                    .padding(4.dp)
                    .background(Color.White.copy(alpha = 0.7f), RoundedCornerShape(4.dp))
                    .padding(horizontal = 4.dp),
        )
    }
}

private val CREDIT_TARGET = 48.dp

/** How the driver wants the map to follow: which way is up and how close. */
@Immutable
data class FollowChoice(
    val northUp: Boolean = false,
    val closer: Double = 0.0,
    /** Buildings drawn with their height, where the map knows it. */
    val buildings: Boolean = false,
    /** Seen from straight above, with nothing raised. */
    val flat: Boolean = false,
)

/**
 * Moves the camera with each position, without recomposing anything. It waits for a [map] with
 * its style loaded: a move asked of a map still loading is dropped, and with no new position
 * after it, as on the way back from the small window with no signal, nothing would ask again.
 */
@Composable
private fun FollowCamera(
    map: MapLibreMap?,
    drive: StateFlow<DriveState?>,
    frame: CameraFrame,
    choice: FollowChoice,
    junction: JunctionState?,
) {
    val screen = LocalLifecycleOwner.current
    LaunchedEffect(map, drive, frame, choice, junction, screen) {
        val ready = map ?: return@LaunchedEffect
        var lastFixMs = 0L
        var seen: Point? = null
        var left = false
        screen.whileShown {
            var aimed: Pair<CameraAim, Boolean>? = null
            var zoom: Double? = null
            // Back from another app the vehicle is elsewhere: the map is there at once.
            var jump = left
            left = true
            // The junction ahead can become known with the vehicle standing still.
            val hard = snapshotFlow { junction?.view != null }
            drive.filterNotNull().combine(hard, ::Pair).collect { (state, near) ->
                // The state also changes in ways that move nothing, as a new time left.
                val aim = cameraAim(state)
                if (aimed == aim to near) return@collect
                aimed = aim to near
                val nowMs = SystemClock.elapsedRealtime()
                val glide = glideMillis(nowMs - lastFixMs)
                // A move with no new position, as a pause, is not a fix: it must not shorten the
                // glide to the next one.
                if (state.position != seen) {
                    seen = state.position
                    lastFixMs = nowMs
                }
                val usual = followView(state.speedKph, choice.flat, choice.closer)
                val close = closeUp(usual, state.next?.distanceM.takeIf { near })
                junction?.closeUp = close != usual
                val view = close.copy(zoom = zoomStep(zoom.takeUnless { jump }, close.zoom))
                zoom = view.zoom
                val move = CameraUpdateFactory.newCameraPosition(followCamera(aim, view, frame, choice))
                // Constant speed over the time between two positions: the map glides instead of
                // surging and stopping once per fix.
                if (jump) ready.moveCamera(move) else ready.easeCamera(move, glide, false)
                jump = false
            }
        }
    }
}

private fun followCamera(
    aim: CameraAim,
    view: FollowView,
    frame: CameraFrame,
    choice: FollowChoice,
): CameraPosition =
    CameraPosition
        .Builder()
        .target(LatLng(aim.lat, aim.lng))
        .zoom(view.zoom)
        .tilt(view.tilt)
        .bearing(if (choice.northUp) 0.0 else aim.bearingDeg)
        .padding(frame.left.toDouble(), frame.top.toDouble(), frame.right.toDouble(), 0.0)
        .build()

/** The points drawn on the map that are not the route: its named places and what stands beside it. */
private class Marked(
    val places: List<Point>,
    val beside: RoadMarks?,
    /** The map is close to a hard junction: what would cover its roads steps aside. */
    val clear: Boolean,
)

/**
 * The named places of the file, or the one place being looked at. There are few of them, so
 * they are written where they are read.
 */
@Composable
private fun Places(
    map: MapLibreMap?,
    style: Style?,
    marked: Marked,
    target: PlaceTarget,
    drive: StateFlow<DriveState?>,
) {
    PlaceOnMap(map, style, target)
    WayBackLayer(style, drive, LocalWayBack.current)
    ToPlaceLine(style, drive, target.toward)
    RoadMarksLayer(style, marked.beside, marked.clear)
    OwnAlertLayer(style)
    OtherRoutes(style, target.others, target.blocked)
    NearbyLayer(style, LocalNearby.current)
    StopNumbersLayer(style, LocalStops.current)
    AvoidedMarksLayer(style, LocalAvoided.current)
    FloodLayers(style, LocalFloods.current)
    SignNames(map, style)
    val places = marked.places
    LaunchedEffect(style, places) {
        val loaded = style ?: return@LaunchedEffect
        val features = places.map { Feature.fromGeometry(GeoPoint.fromLngLat(it.lng, it.lat)) }
        loaded.getSourceAs<GeoJsonSource>(PLACES_SOURCE)?.setGeoJson(FeatureCollection.fromFeatures(features))
    }
}

/** The layers of the route and of what stands on it. [TraveledPart] colors the route. */
private fun addRouteLayers(style: Style) {
    addRouteLine(style)
    addNearLayer(style)
    addToPlaceLayer(style)
    addWayBackLayer(style)
    style.addSource(GeoJsonSource(PLACES_SOURCE))
    style.addLayer(
        CircleLayer("dw-places", PLACES_SOURCE).withProperties(
            PropertyFactory.circleRadius(PLACE_RADIUS),
            PropertyFactory.circleColor(Color.White.toArgb()),
            PropertyFactory.circleStrokeColor(Navy.toArgb()),
            PropertyFactory.circleStrokeWidth(PLACE_STROKE),
        ),
    )
}

private const val PLACES_SOURCE = "dw-places"
private const val PLACE_RADIUS = 6f
private const val PLACE_STROKE = 3f
