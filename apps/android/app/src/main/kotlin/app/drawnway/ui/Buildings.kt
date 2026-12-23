package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.drawnway.core.DriveState
import kotlinx.coroutines.flow.StateFlow
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.layers.FillExtrusionLayer
import org.maplibre.android.style.layers.Property.NONE
import org.maplibre.android.style.layers.Property.VISIBLE
import org.maplibre.android.style.layers.PropertyFactory.fillExtrusionBase
import org.maplibre.android.style.layers.PropertyFactory.fillExtrusionColor
import org.maplibre.android.style.layers.PropertyFactory.fillExtrusionHeight
import org.maplibre.android.style.layers.PropertyFactory.fillExtrusionOpacity
import org.maplibre.android.style.layers.PropertyFactory.visibility

private const val RAISED_LAYER = "dw-buildings-3d"
private const val FLAT_LAYER = "buildings"
private const val BASEMAP = "basemap"
private const val SOURCE_LAYER = "building"
private const val MIN_ZOOM = 15f

/** Nearly the color of the ground, and clear enough that a street behind a building still shows. */
private const val DAY_COLOR = "#f1f2f2"
private const val DAY_OPACITY = 0.45f
private const val NIGHT_COLOR = "#22334a"
private const val NIGHT_OPACITY = 0.55f

/** Above this speed raised buildings are hidden: they cost frames and hide the road ahead. */
private const val HIDE_ABOVE_KPH = 60.0

/** Below this speed they come back. Lower than the other, so they do not flicker around it. */
private const val SHOW_BELOW_KPH = 50.0

/**
 * Whether buildings are raised now, given whether they were a moment ago. Never while saving
 * battery, and not at speed. With no position, as before a trip, they are.
 */
internal fun buildingsRaised(
    were: Boolean,
    wanted: Boolean,
    saving: Boolean,
    speedKph: Double?,
): Boolean =
    when {
        !wanted || saving -> false
        speedKph == null || !speedKph.isFinite() -> true
        were -> speedKph <= HIDE_ABOVE_KPH
        else -> speedKph < SHOW_BELOW_KPH
    }

/** Draws buildings with their height when the driver asked for it. The layer is added on first use. */
@Composable
internal fun Buildings(
    style: Style?,
    drive: StateFlow<DriveState?>,
    wanted: Boolean,
    saving: Boolean,
) {
    // The speed is followed whether or not there is a style to draw on: while a new one loads,
    // as the one for the night, a speed that crosses a mark must not be missed, or buildings
    // hidden at speed would come back too early. It changes at two speeds, not at every fix.
    var raised by remember { mutableStateOf(buildingsRaised(true, wanted, saving, drive.value?.speedKph)) }
    val screen = LocalLifecycleOwner.current
    LaunchedEffect(drive, wanted, saving, screen) {
        screen.whileShown { drive.collect { fix -> raised = buildingsRaised(raised, wanted, saving, fix?.speedKph) } }
    }
    val dark = LocalDarkTheme.current
    LaunchedEffect(style, raised) { style?.let { raise(it, raised, dark) } }
}

private fun raise(
    style: Style,
    raised: Boolean,
    dark: Boolean,
) {
    // A style with no such buildings, as one from another map, is left as it is.
    if (style.getLayer(FLAT_LAYER) == null || style.getSource(BASEMAP) == null) return
    val layer = style.getLayer(RAISED_LAYER)
    if (layer == null && raised) {
        style.addLayerAbove(
            FillExtrusionLayer(RAISED_LAYER, BASEMAP).withSourceLayer(SOURCE_LAYER).apply { minZoom = MIN_ZOOM }.withProperties(
                fillExtrusionColor(if (dark) NIGHT_COLOR else DAY_COLOR),
                fillExtrusionHeight(get("render_height")),
                fillExtrusionBase(get("render_min_height")),
                fillExtrusionOpacity(if (dark) NIGHT_OPACITY else DAY_OPACITY),
            ),
            FLAT_LAYER,
        )
    } else {
        layer?.setProperties(visibility(if (raised) VISIBLE else NONE))
    }
}
