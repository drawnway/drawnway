package app.drawnway.ui

import androidx.activity.compose.BackHandler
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.BuildConfig
import app.drawnway.Drawing
import app.drawnway.Loop
import app.drawnway.Phase
import app.drawnway.PlacePin
import app.drawnway.R
import app.drawnway.RouteDrawing
import app.drawnway.UiState
import app.drawnway.addByHand
import app.drawnway.addStop
import app.drawnway.core.Point
import app.drawnway.core.RouteHeights
import app.drawnway.goRound
import app.drawnway.insert
import app.drawnway.joined
import app.drawnway.line
import app.drawnway.picking
import app.drawnway.reordered
import app.drawnway.returned
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap

private const val APP_STATE = "app"

/** The screen of a route being drawn while there is one and no trip is open, and [app] otherwise. */
@Composable
internal fun DrawingOr(
    routeDrawing: RouteDrawing,
    state: UiState,
    /** Refuses what another app handed over, when something was. It needs the drawing out of the way. */
    refuseHanded: (() -> Unit)?,
    places: DrawingPlaces,
    app: @Composable () -> Unit,
) {
    val kept = rememberSaveableStateHolder()
    val drawing = routeDrawing.drawing.collectAsStateWithLifecycle().value
    if (drawing == null || state.phase != Phase.Idle) {
        kept.SaveableStateProvider(APP_STATE, app)
    } else {
        CompositionLocalProvider(LocalUnits provides state.preferences.unitsInUse) {
            DrawScreen(routeDrawing, drawing, state, places)
        }
        if (refuseHanded != null) {
            if (!drawing.losesWork) {
                LaunchedEffect(routeDrawing) { routeDrawing.close(bringBack = false) }
            } else {
                DiscardDialog(onDiscard = { routeDrawing.close(bringBack = false) }, onDismiss = refuseHanded)
            }
        }
    }
}

/** Where a stop is looked for by its name, its address or its coordinates. */
internal class DrawingPlaces(
    val actions: PlaceActions,
    /** Reads coordinates typed by the driver. */
    val read: (String) -> PlacePin,
    val heights: suspend (List<Point>) -> RouteHeights?,
)

/** What the panel of a drawing asks for. */
internal class DrawActions(
    val edit: ((Drawing) -> Drawing) -> Unit,
    /** Picks the next point, or the one before, and looks at it. */
    val step: (Int) -> Unit,
    /** Adds a point in the middle of the map, as a tap there does. */
    val addHere: () -> Unit,
    /** Moves the point picked to the middle of the map, as a drag does. */
    val moveHere: (Int) -> Unit,
    val ask: (DrawQuestion) -> Unit,
    /** Asks for the other ways to drive the leg that starts at a point. */
    val compareWays: (Int) -> Unit,
    /** Asks again for the legs nobody answered for. */
    val askAgain: () -> Unit,
    val heights: suspend (List<Point>) -> RouteHeights?,
)

/** What is open over a drawing. */
internal enum class DrawQuestion { Name, Leave, Order, Loop, Place }

@Composable
private fun DrawScreen(
    routeDrawing: RouteDrawing,
    drawing: Drawing,
    state: UiState,
    places: DrawingPlaces,
) {
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var asked by rememberSaveable { mutableStateOf<DrawQuestion?>(null) }
    val online by rememberOnline()
    LaunchedEffect(online) { if (online) routeDrawing.askAgain() }
    var byHand by rememberSaveable { mutableStateOf(false) }
    val close: () -> Unit = {
        if (!drawing.losesWork) {
            routeDrawing.close()
        } else {
            asked = DrawQuestion.Leave
        }
    }
    BackHandler(onBack = close)
    val actions = drawActions(routeDrawing, drawing, map, places.heights) { asked = it }
    val gestures =
        DrawGestures(
            add = { at -> routeDrawing.edit { it.add(at) } },
            select = { index -> routeDrawing.edit { it.select(index) } },
            move = { index, to -> routeDrawing.edit { it.move(index, to) } },
            insert = { leg, at -> routeDrawing.edit { it.insert(leg, at) } },
            drawn = { line -> routeDrawing.edit { it.addByHand(line) } },
        )
    val styleUrl = if (LocalDarkTheme.current) BuildConfig.MAP_STYLE_NIGHT else BuildConfig.MAP_STYLE_DAY
    MapAndPanel(
        map = { room ->
            Box(room) {
                DrawMap(styleUrl, drawing, routeDrawing.startArea, gestures, byHand, { map = it }, Modifier.fillMaxSize())
                Crosshair(Modifier.align(Alignment.Center))
                MapButtons(map, close)
            }
        },
        panel = { room -> DrawPanel(drawing, actions, byHand, { byHand = it }, room) },
    )
    DrawQuestions(asked, drawing, routeDrawing, state, places, { map.middle() }) { asked = null }
    if (drawing.asksStart) {
        JoinQuestion(drawing.trace, state, places, { routeDrawing.edit { it.copy(asksStart = false) } }) { start, join ->
            routeDrawing.edit { it.joined(start, join) }
            map?.showWhole(drawing.joined(start, join).trace.line())
        }
    }
}

/** The dialog or the search open over the drawing, if any is. */
@Composable
private fun DrawQuestions(
    asked: DrawQuestion?,
    drawing: Drawing,
    routeDrawing: RouteDrawing,
    state: UiState,
    places: DrawingPlaces,
    middle: () -> Point?,
    done: () -> Unit,
) {
    val edit = { change: (Drawing) -> Drawing ->
        done()
        routeDrawing.edit(change)
    }
    when (asked) {
        DrawQuestion.Name -> {
            val unnamed = stringResource(R.string.draw_unnamed)
            NameDialog(stringResource(R.string.draw_name), drawing.name, onDismiss = done) { name ->
                done()
                routeDrawing.save(name, unnamed)
            }
        }

        DrawQuestion.Leave -> {
            DiscardDialog(onDiscard = { routeDrawing.close() }, onDismiss = done)
        }

        DrawQuestion.Order -> {
            OrderDialog(drawing.trace.points, onDismiss = done) { order, back ->
                edit { now -> now.reordered(order).let { if (back) it.returned(oneStep = it !== now) else it } }
            }
        }

        DrawQuestion.Loop -> {
            val start = drawing.trace.points.firstOrNull() ?: remember { middle() }
            LoopDialog(onDismiss = done) { meters -> start?.let { from -> edit { it.goRound(Loop(from, meters, toward = 0.0)) } } }
        }

        DrawQuestion.Place -> {
            val pick = { place: PlacePin -> routeDrawing.edit { it.addStop(place.point, place.name) } }
            val search = remember(places) { places.actions.picking(places.read, pick) }
            // A route is no place to stop at.
            SearchScreen(state.copy(saved = emptyList()), search, onOpenRoute = {}, onPickOnMap = {}, onDone = done)
        }

        null -> {}
    }
}

private fun MapLibreMap?.middle(): Point? = this?.cameraPosition?.target?.let { Point(it.latitude, it.longitude) }

/** The buttons that do what a tap and a drag on the map do, for who cannot make them. */
private fun drawActions(
    routeDrawing: RouteDrawing,
    drawing: Drawing,
    map: MapLibreMap?,
    heights: suspend (List<Point>) -> RouteHeights?,
    ask: (DrawQuestion) -> Unit,
): DrawActions =
    DrawActions(
        edit = routeDrawing::edit,
        step = { by ->
            val next = drawing.selectNext(by)
            routeDrawing.edit { it.selectNext(by) }
            next.selected?.let(next.trace.points::getOrNull)?.let {
                map?.animateCamera(CameraUpdateFactory.newLatLng(LatLng(it.lat, it.lng)))
            }
        },
        addHere = { map.middle()?.let { at -> routeDrawing.edit { it.add(at) } } },
        moveHere = { index -> map.middle()?.let { at -> routeDrawing.edit { it.move(index, at) } } },
        ask = ask,
        compareWays = routeDrawing::compareWays,
        askAgain = routeDrawing::askAgain,
        heights = heights,
    )

/** Where "Add point" and "Move here" put the point. */
@Composable
private fun Crosshair(modifier: Modifier = Modifier) {
    Canvas(modifier.size(24.dp)) {
        val width = 2.dp.toPx()
        drawLine(Navy, center.copy(x = 0f), center.copy(x = size.width), width)
        drawLine(Navy, center.copy(y = 0f), center.copy(y = size.height), width)
    }
}

/** Over the map: the way out, and zoom for who cannot pinch. */
@Composable
private fun BoxScope.MapButtons(
    map: MapLibreMap?,
    onClose: () -> Unit,
) {
    val insets = WindowInsets.safeDrawing.only(mapInsets(LocalPanelBeside.current))
    FilledTonalIconButton(
        onClose,
        Modifier
            .align(Alignment.TopStart)
            .windowInsetsPadding(insets)
            .padding(12.dp)
            .size(48.dp),
    ) {
        Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.close))
    }
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.align(Alignment.TopEnd).windowInsetsPadding(insets).padding(12.dp),
    ) {
        val zoomIn = stringResource(R.string.draw_zoom_in)
        val zoomOut = stringResource(R.string.draw_zoom_out)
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
