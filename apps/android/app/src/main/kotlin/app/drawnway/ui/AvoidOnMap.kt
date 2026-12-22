package app.drawnway.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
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
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.canAvoid
import app.drawnway.core.Point
import app.drawnway.nearestOnLine
import app.drawnway.nearestRoadName
import app.drawnway.shownLine
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.style.sources.VectorSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.MultiLineString
import org.maplibre.geojson.Point as GeoPoint

private const val AVOIDED = "dw-avoided"

/** Where the vector tiles of the driving styles keep the names of the roads. */
private const val BASEMAP = "basemap"
private const val NAMES_LAYER = "transportation_name"
private const val NAME = "name"

/** The spots the plan stays away from. Handed to the map this way, as the stops are. */
internal val LocalAvoided = compositionLocalOf<List<Point>> { emptyList() }

/**
 * What the map does about places, where a long press on the route of a calculated road asks
 * whether to avoid the road there. Shows that question while it is open.
 */
@Composable
internal fun rememberAvoidingTarget(
    state: UiState,
    places: PlaceActions,
): PlaceTarget {
    val line = state.shownLine()
    // A question is about the line it was asked on: it goes with it.
    var asked by remember(line) { mutableStateOf<Point?>(null) }
    val names = LocalAlwaysAvoided.current.names
    val target = placeTarget(state, places.pin)
    if (!state.canAvoid()) return target
    asked?.let { spot ->
        AvoidQuestion(
            onAvoid = {
                asked = null
                names.note(spot)
                places.roads.avoid(spot)
            },
            onDismiss = { asked = null },
        )
    }
    // Away from the route a long press does what it did before.
    val otherwise = target.onLongPress
    return target.copy(
        onLongPress = { pressed, fingerM ->
            // The reach is the finger's: with the whole route on screen a fixed distance is under a pixel.
            val onRoute = nearestOnLine(line, pressed, maxOf(fingerM, AVOID_REACH_M))
            if (onRoute != null) asked = onRoute else otherwise?.invoke(pressed, fingerM)
        },
    )
}

@Composable
private fun AvoidQuestion(
    onAvoid: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.avoid_road_title)) },
        confirmButton = {
            TextButton(onClick = onAvoid, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.avoid_road_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

/** A "no entry" sign on each spot the route stays away from. */
@Composable
internal fun AvoidedMarksLayer(
    style: Style?,
    avoided: List<Point>,
) {
    val context = LocalContext.current
    val names = LocalAlwaysAvoided.current.names
    DisposableEffect(style, names) {
        names.read = style?.let { loaded -> { spot -> roadNameAt(loaded, spot) } }
        onDispose { names.read = null }
    }
    LaunchedEffect(style, avoided) {
        val loaded = style ?: return@LaunchedEffect
        if (loaded.getSource(AVOIDED) == null) {
            // Nothing is added to the map before there is something to show on it.
            if (avoided.isEmpty()) return@LaunchedEffect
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
        val marks = avoided.map { Feature.fromGeometry(GeoPoint.fromLngLat(it.lng, it.lat)) }
        loaded.getSourceAs<GeoJsonSource>(AVOIDED)?.setGeoJson(FeatureCollection.fromFeatures(marks))
    }
}

/** Null with no tiles to read, or while another style is on its way. */
private fun roadNameAt(
    style: Style,
    spot: Point,
): String? {
    if (!style.isFullyLoaded) return null
    val features = style.getSourceAs<VectorSource>(BASEMAP)?.querySourceFeatures(arrayOf(NAMES_LAYER), Expression.has(NAME)).orEmpty()
    return nearestRoadName(features.flatMap(::namedLines), spot)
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
