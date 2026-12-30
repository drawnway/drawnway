package app.drawnway.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.Entered
import app.drawnway.R
import app.drawnway.WayBackActions
import app.drawnway.WayBackProblem
import app.drawnway.WayBackShown
import app.drawnway.core.DriveState
import app.drawnway.core.Point
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point as GeoPoint

private const val SOURCE = "dw-way-back"
private const val PROBLEM_MS = 5_000L
private const val WIDTH = 6f
private const val CASING_WIDTH = 10f
private const val DASH = 1.4f
private const val GAP = 1f

/** Reddish purple of a palette made for color blind readers: apart from the green and the blue of a route. */
private val PathColor = Color(0xFFCC79A7)

/** The way back the map draws. */
internal val LocalWayBack = staticCompositionLocalOf<StateFlow<WayBackShown>> { MutableStateFlow(WayBackShown()) }

/**
 * The path back over the route: dashed on a white edge, so that its shape and not only its color
 * tells it apart from the drawn line.
 */
internal fun addWayBackLayer(style: Style) {
    style.addSource(GeoJsonSource(SOURCE))
    style.addUnderNames(
        LineLayer("dw-way-back-casing", SOURCE).withProperties(
            PropertyFactory.lineColor(Color.White.toArgb()),
            PropertyFactory.lineWidth(CASING_WIDTH),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
        ),
    )
    style.addUnderNames(
        LineLayer("dw-way-back-line", SOURCE).withProperties(
            PropertyFactory.lineColor(PathColor.toArgb()),
            PropertyFactory.lineWidth(WIDTH),
            PropertyFactory.lineDasharray(arrayOf(DASH, GAP)),
        ),
    )
}

/** Draws the path while the core holds it, and clears it once the core lets it go. */
@Composable
internal fun WayBackLayer(
    style: Style?,
    drive: StateFlow<DriveState?>,
    shown: StateFlow<WayBackShown>,
) {
    val held by remember(drive) { drive.map { it?.wayBack == true }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(false)
    val state by shown.collectAsStateWithLifecycle()
    val path = if (held) state.path else emptyList()
    LaunchedEffect(style, path) {
        style?.getSourceAs<GeoJsonSource>(SOURCE)?.setGeoJson(wayBackGeoJson(path))
    }
}

internal fun wayBackGeoJson(path: List<Point>): FeatureCollection {
    if (path.size < 2) return FeatureCollection.fromFeatures(emptyList())
    val points = path.map { GeoPoint.fromLngLat(it.lng, it.lat) }
    return FeatureCollection.fromFeature(Feature.fromGeometry(LineString.fromLngLats(points)))
}

/** What the screen offers off the route. */
internal enum class WayBackStage { Hidden, Offered, Asking }

/** Whether the button is [offered] is the core's to say. */
internal fun wayBackStage(
    offered: Boolean,
    asking: Boolean,
): WayBackStage =
    when {
        !offered -> WayBackStage.Hidden
        asking -> WayBackStage.Asking
        else -> WayBackStage.Offered
    }

/** The "Way back" button, and why the last tap drew nothing. */
@Composable
internal fun WayBackOffer(
    drive: StateFlow<DriveState?>,
    actions: WayBackActions,
    /** The way asked for leads to a charger. */
    toCharger: Boolean,
) {
    val offered by remember(drive) { drive.map { it?.wayBackOffered == true }.distinctUntilChanged() }
        .collectAsStateWithLifecycle(false)
    val state by actions.shown.collectAsStateWithLifecycle()
    val stage = wayBackStage(offered, state.asking)
    if (stage == WayBackStage.Hidden && state.entered.isEmpty() && !state.through) return
    // A message of an earlier time off the route is not for this one.
    DisposableEffect(actions) { onDispose { actions.dismiss() } }
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (stage != WayBackStage.Hidden) {
            Button(
                onClick = actions.ask,
                enabled = stage == WayBackStage.Offered,
                // Over the map a see-through button is not read.
                colors =
                    ButtonDefaults.buttonColors(
                        disabledContainerColor = MaterialTheme.colorScheme.surface,
                        disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                modifier = Modifier.heightIn(min = 56.dp),
            ) {
                Text(
                    stringResource(if (toCharger) R.string.ev_way_ask else R.string.way_back),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
        state.problem?.let { WayBackNote(it, toCharger, actions.dismiss) }
        if (state.entered.isNotEmpty() || state.through) EnteredNote(state, actions.dismiss)
    }
}

/** Why a tap on "Way back" drew nothing, on the phone and in the car. */
@StringRes
internal fun wayBackProblemText(
    problem: WayBackProblem,
    toCharger: Boolean = false,
): Int =
    when (problem) {
        WayBackProblem.NoConnection -> R.string.way_back_offline
        WayBackProblem.NoWay -> if (toCharger) R.string.ev_way_none else R.string.way_back_none
        WayBackProblem.ServiceError -> R.string.way_back_service_error
    }

@Composable
private fun WayBackNote(
    problem: WayBackProblem,
    toCharger: Boolean,
    dismiss: () -> Unit,
) {
    LaunchedEffect(problem) {
        delay(PROBLEM_MS)
        dismiss()
    }
    Surface(shape = MaterialTheme.shapes.medium, shadowElevation = 4.dp) {
        val spoken = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
        Text(stringResource(wayBackProblemText(problem, toCharger)), modifier = spoken.padding(horizontal = 16.dp, vertical = 10.dp))
    }
}

@Composable
private fun EnteredNote(
    state: WayBackShown,
    dismiss: () -> Unit,
) {
    LaunchedEffect(state.entered, state.through) {
        delay(PROBLEM_MS)
        dismiss()
    }
    Surface(shape = MaterialTheme.shapes.medium, shadowElevation = 4.dp) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            if (state.through) Said(stringResource(R.string.way_back_through), failed = true)
            StillEntered(state.entered)
        }
    }
}
