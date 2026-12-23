package app.drawnway.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.BuildConfig
import app.drawnway.Drawing
import app.drawnway.Phase
import app.drawnway.R
import app.drawnway.RouteDrawing
import app.drawnway.UiState
import app.drawnway.core.Point
import app.drawnway.deviceCountry
import app.drawnway.lengthMeters
import app.drawnway.line
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap

private const val TURNED_ROUND = 180f

private const val APP_STATE = "app"

/** The screen of a route being drawn while there is one and no trip is open, and [app] otherwise. */
@Composable
internal fun DrawingOr(
    routeDrawing: RouteDrawing,
    state: UiState,
    /** Refuses what another app handed over, when something was. It needs the drawing out of the way. */
    refuseHanded: (() -> Unit)?,
    app: @Composable () -> Unit,
) {
    val kept = rememberSaveableStateHolder()
    val drawing = routeDrawing.drawing.collectAsStateWithLifecycle().value
    if (drawing == null || state.phase != Phase.Idle) {
        kept.SaveableStateProvider(APP_STATE, app)
    } else {
        CompositionLocalProvider(LocalUnits provides state.preferences.unitsIn(deviceCountry())) {
            DrawScreen(routeDrawing, drawing)
        }
        if (refuseHanded != null) {
            if (drawing.trace.points.isEmpty()) {
                LaunchedEffect(routeDrawing) { routeDrawing.close() }
            } else {
                DiscardDialog(onDiscard = routeDrawing::close, onDismiss = refuseHanded)
            }
        }
    }
}

/** What the panel of a drawing asks for. */
private class DrawActions(
    val edit: ((Drawing) -> Drawing) -> Unit,
    /** Picks the next point, or the one before, and looks at it. */
    val step: (Int) -> Unit,
    /** Adds a point in the middle of the map, as a tap there does. */
    val addHere: () -> Unit,
    /** Moves the point picked to the middle of the map, as a drag does. */
    val moveHere: (Int) -> Unit,
    val save: () -> Unit,
)

@Composable
private fun DrawScreen(
    routeDrawing: RouteDrawing,
    drawing: Drawing,
) {
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var naming by rememberSaveable { mutableStateOf(false) }
    var leaving by rememberSaveable { mutableStateOf(false) }
    val close: () -> Unit = {
        if (drawing.trace.points.isEmpty()) {
            routeDrawing.close()
        } else {
            leaving = true
        }
    }
    BackHandler(onBack = close)
    val actions = drawActions(routeDrawing, drawing, map) { naming = true }
    val gestures =
        DrawGestures(
            add = { at -> routeDrawing.edit { it.add(at) } },
            select = { index -> routeDrawing.edit { it.select(index) } },
            move = { index, to -> routeDrawing.edit { it.move(index, to) } },
        )
    val styleUrl = if (LocalDarkTheme.current) BuildConfig.MAP_STYLE_NIGHT else BuildConfig.MAP_STYLE_DAY
    MapAndPanel(
        map = { room ->
            Box(room) {
                DrawMap(styleUrl, drawing, routeDrawing.startArea, gestures, { map = it }, Modifier.fillMaxSize())
                Crosshair(Modifier.align(Alignment.Center))
                MapButtons(map, close)
            }
        },
        panel = { room -> DrawPanel(drawing, actions, room) },
    )
    if (naming) {
        val save = { name: String ->
            naming = false
            routeDrawing.save(name)
        }
        NameDialog(onSave = save, onDismiss = { naming = false })
    }
    if (leaving) DiscardDialog(onDiscard = routeDrawing::close, onDismiss = { leaving = false })
}

/** The buttons that do what a tap and a drag on the map do, for who cannot make them. */
private fun drawActions(
    routeDrawing: RouteDrawing,
    drawing: Drawing,
    map: MapLibreMap?,
    save: () -> Unit,
): DrawActions {
    val middle = { map?.cameraPosition?.target?.let { Point(it.latitude, it.longitude) } }
    return DrawActions(
        edit = routeDrawing::edit,
        step = { by ->
            val next = drawing.selectNext(by)
            routeDrawing.edit { it.selectNext(by) }
            next.selected?.let(next.trace.points::getOrNull)?.let {
                map?.animateCamera(CameraUpdateFactory.newLatLng(LatLng(it.lat, it.lng)))
            }
        },
        addHere = { middle()?.let { at -> routeDrawing.edit { it.add(at) } } },
        moveHere = { index -> middle()?.let { at -> routeDrawing.edit { it.move(index, at) } } },
        save = save,
    )
}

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

@Composable
private fun DrawPanel(
    drawing: Drawing,
    actions: DrawActions,
    modifier: Modifier = Modifier,
) {
    Surface(shadowElevation = 8.dp, modifier = modifier) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier =
                Modifier
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(panelInsets(LocalPanelBeside.current)))
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            DrawnSoFar(drawing)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(value = drawing.followRoads, role = Role.Switch) { on -> actions.edit { it.copy(followRoads = on) } },
            ) {
                Text(stringResource(R.string.draw_follow), Modifier.weight(1f))
                Switch(checked = drawing.followRoads, onCheckedChange = null)
            }
            if (drawing.trace.points.isNotEmpty()) PointRows(drawing, actions)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Button(actions.addHere, enabled = drawing.canAdd, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.draw_add))
                }
                OutlinedButton(
                    onClick = { actions.edit { it.undo() } },
                    enabled = drawing.canUndo,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.draw_undo)) }
                val whole = drawing.trace.points.size >= 2 && !drawing.waiting
                Button(actions.save, enabled = whole, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.save))
                }
            }
        }
    }
}

/** How much is drawn, and what became of the last leg. */
@Composable
private fun DrawnSoFar(drawing: Drawing) {
    val meters = remember(drawing.trace) { lengthMeters(drawing.trace.line()) }
    val points = drawing.trace.points.size
    val about = "${pluralStringResource(R.plurals.draw_points, points, points)} · ${rememberDistanceText(meters)}"
    // The shortest distance written is ten meters, which an empty drawing is not.
    if (points > 0) Text(about, style = MaterialTheme.typography.titleMedium)
    val news =
        when {
            drawing.waiting -> R.string.draw_finding
            drawing.roadMissed -> R.string.draw_no_road
            else -> null
        }
    if (news != null) Text(stringResource(news), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}

/** Picking a point without touching it on the map, and what can be done with the one picked. */
@Composable
private fun PointRows(
    drawing: Drawing,
    actions: DrawActions,
) {
    val count = drawing.trace.points.size
    val selected = drawing.selected
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        IconButton({ actions.step(-1) }, Modifier.size(48.dp)) {
            Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.draw_previous))
        }
        Text(
            text = selected?.let { stringResource(R.string.draw_point, it + 1, count) }.orEmpty(),
            modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
        )
        IconButton({ actions.step(1) }, Modifier.size(48.dp)) {
            Icon(
                painterResource(R.drawable.ic_back),
                contentDescription = stringResource(R.string.draw_next),
                modifier = Modifier.rotate(TURNED_ROUND),
            )
        }
    }
    if (selected == null) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        TextButton(onClick = { actions.moveHere(selected) }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.draw_move))
        }
        TextButton(onClick = { actions.edit { it.remove(selected) } }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.draw_remove))
        }
    }
}

@Composable
private fun NameDialog(
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.draw_name)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.draw_name)) },
                singleLine = true,
            )
        },
        confirmButton = {
            TextButton(onClick = { onSave(name) }, enabled = name.isNotBlank(), modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun DiscardDialog(
    onDiscard: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.draw_discard)) },
        confirmButton = {
            TextButton(onClick = onDiscard, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.draw_discard_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.cancel)) }
        },
    )
}
