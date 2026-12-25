package app.drawnway.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import app.drawnway.AVOID_REACH_M
import app.drawnway.LineActions
import app.drawnway.NAME_REACH_M
import app.drawnway.Phase
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.canAvoid
import app.drawnway.core.Point
import app.drawnway.nearestOnLine
import app.drawnway.nearestRoadName
import app.drawnway.shownLine
import app.drawnway.spots
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point as GeoPoint

private const val AVOIDED = "dw-avoided"
private const val AVOIDED_AREAS = "dw-avoided-areas"

/** Where the vector tiles of the driving styles keep the names of the roads. */
private const val NAMES_LAYER = "transportation_name"
private const val NAME = "name"

/** The spots the plan stays away from. Handed to the map this way, as the stops are. */
internal val LocalAvoided = compositionLocalOf<List<Point>> { emptyList() }

/** Where the map was pressed, and whether that is on the line of a route that can go round it. */
private data class Pressed(
    val spot: Point,
    val onRoute: Boolean,
    /** The place on the open route a note can be written at. */
    val noteAt: Point? = null,
    /** On the corrected line, which takes no note: it says so instead. */
    val noteElsewhere: Boolean = false,
)

/**
 * What the map does about places, where a long press on the route of a calculated road, or
 * anywhere with a route open, asks what to keep away from. Shows that question while it is open.
 * With no route a long press marks the place, whose card offers the same.
 */
@Composable
internal fun rememberAvoidingTarget(
    state: UiState,
    places: PlaceActions,
    line: LineActions,
): PlaceTarget {
    val shown = state.shownLine()
    // A question is about the line it was asked on: it goes with it.
    var asked by remember(shown) { mutableStateOf<Pressed?>(null) }
    val target = placeTarget(state, places.pin)
    val canAvoid = state.canAvoid()
    // After the trip too, when the driver knows which stretch not to take again.
    if (!canAvoid && state.phase != Phase.Ready && state.phase != Phase.Arrived) return target
    asked?.let { AvoidQuestion(it, places, line, onDone = { asked = null }) }
    // Away from the route a long press does what it did before, when it did something.
    val otherwise = target.onLongPress
    return target.copy(
        onLongPress = { pressed, fingerM ->
            // The reach is the finger's: with the whole route on screen a fixed distance is under a pixel.
            val onLine = nearestOnLine(shown, pressed, maxOf(fingerM, AVOID_REACH_M))
            val onRoute = onLine.takeIf { canAvoid }
            // A corrected version is written again from the line, and would lose the note.
            val ofLibrary = onLine.takeIf { state.phase == Phase.Ready && state.route?.id != null }
            val noteAt = ofLibrary.takeIf { state.route?.corrected == false }
            val elsewhere = ofLibrary != null && noteAt == null
            when {
                onRoute != null -> asked = Pressed(onRoute, onRoute = true, noteAt, elsewhere)
                otherwise != null -> otherwise(pressed, fingerM)
                else -> asked = Pressed(onLine ?: pressed, onRoute = false, noteAt, elsewhere)
            }
        },
    )
}

@Composable
private fun AvoidQuestion(
    pressed: Pressed,
    places: PlaceActions,
    line: LineActions,
    onDone: () -> Unit,
) {
    var writing by remember(pressed) { mutableStateOf(false) }
    if (writing && pressed.noteAt != null) {
        NoteDialog(
            onSave = { text ->
                onDone()
                line.addNote(pressed.noteAt, text)
            },
            onDismiss = onDone,
        )
        return
    }
    val names = LocalAlwaysAvoided.current.names
    val refused = LocalRefused.current
    val spot = pressed.spot
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(stringResource(R.string.refused_list_ask_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                // Only for a place on a route that can be asked for again.
                if (pressed.onRoute) {
                    MenuRow(stringResource(R.string.avoid_road_confirm)) {
                        onDone()
                        names.note(spot)
                        places.roads.avoid(spot)
                    }
                }
                if (pressed.noteAt != null) MenuRow(stringResource(R.string.note_write)) { writing = true }
                if (pressed.noteElsewhere) {
                    Text(
                        stringResource(R.string.note_not_corrected),
                        Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                MenuRow(stringResource(R.string.refused_list_never_here)) {
                    onDone()
                    names.note(spot)
                    refused.refuseSpot(spot, names.of(spot))
                }
                MenuRow(stringResource(R.string.refused_list_stretch_here)) {
                    onDone()
                    names.note(spot)
                    refused.addStretchAt(spot, names.of(spot))
                }
                MenuRow(stringResource(R.string.refused_list_area_here)) {
                    onDone()
                    refused.addAreaAt(spot)
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDone, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

/** A "no entry" sign on each spot routes stay away from, and a tint on each area. */
@Composable
internal fun AvoidedMarksLayer(
    style: Style?,
    avoided: List<Point>,
) {
    val context = LocalContext.current
    val names = LocalAlwaysAvoided.current.names
    val refused = LocalRefused.current.entries
    val areas = remember(refused) { areasOf(refused) }
    val edge = MaterialTheme.colorScheme.onSurface
    LaunchedEffect(style, areas, edge) {
        style?.let { showAreas(it, AVOIDED_AREAS, areas, edge) }
    }
    val spots = remember(refused, avoided) { (avoided + refused.spots().map { it.point }).distinct() }
    DisposableEffect(style, names) {
        names.read = style?.let { loaded -> { spot -> roadNameAt(loaded, spot) } }
        onDispose { names.read = null }
    }
    LaunchedEffect(style, spots) {
        val loaded = style ?: return@LaunchedEffect
        if (loaded.getSource(AVOIDED) == null) {
            // Nothing is added to the map before there is something to show on it.
            if (spots.isEmpty()) return@LaunchedEffect
            ContextCompat.getDrawable(context, R.drawable.ic_map_avoid)?.toBitmap()?.let { loaded.addImage(AVOIDED, it) }
            loaded.addSource(GeoJsonSource(AVOIDED))
            loaded.addLayer(
                SymbolLayer(AVOIDED, AVOIDED).withProperties(
                    PropertyFactory.iconImage(AVOIDED),
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true),
                ),
            )
        }
        val marks = spots.map { Feature.fromGeometry(GeoPoint.fromLngLat(it.lng, it.lat)) }
        loaded.getSourceAs<GeoJsonSource>(AVOIDED)?.setGeoJson(FeatureCollection.fromFeatures(marks))
    }
}

/** Null with no tiles to read, or while another style is on its way. */
internal fun roadNameAt(
    style: Style,
    spot: Point,
    reachM: Double = NAME_REACH_M,
): String? {
    if (!style.isFullyLoaded) return null
    val features = style.featuresOf(NAMES_LAYER, Expression.has(NAME))
    return nearestRoadName(features.flatMap(::namedLines), spot, reachM)
}

private fun namedLines(feature: Feature): List<Pair<String, List<Point>>> {
    val name = feature.getStringProperty(NAME)?.takeIf { it.isNotBlank() } ?: return emptyList()
    val lines =
        when (val geometry = feature.geometry()) {
            is LineString -> listOf(geometry.coordinates())
            is MultiLineString -> geometry.coordinates()
            else -> emptyList()
        }
    return lines.map { line -> name to line.map { Point(lat = it.latitude(), lng = it.longitude()) } }
}
