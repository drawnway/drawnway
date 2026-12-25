package app.drawnway.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.drawnway.R
import app.drawnway.core.Point
import app.drawnway.region.RegionRow

private const val HALF_LIGHT = 0.5f
private val REGION_ROOM = 148.dp

/** Opens the map where a region is chosen by a tap on it. */
@Composable
internal fun RegionPickerRow(
    rows: List<RegionRow>,
    actions: RegionActions,
    line: @Composable (RegionRow) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    WholeScreenRow(stringResource(R.string.regions_on_map)) { open = true }
    if (open) RegionPicker(rows, actions, line) { open = false }
}

/** What the map shows of the regions: all of them, those kept, and the one chosen. */
internal data class RegionShapes(
    val all: List<List<Point>>,
    val kept: List<List<Point>>,
    val chosen: List<List<Point>>,
)

internal fun shapesOf(
    outlines: Map<String, List<List<Point>>>,
    rows: List<RegionRow>,
    chosen: String?,
): RegionShapes {
    val kept = rows.filter { it.keptBytes > 0 }.flatMap { outlines[it.entry.id].orEmpty() }
    return RegionShapes(outlines.values.flatten(), kept, chosen?.let(outlines::get).orEmpty())
}

@Composable
private fun RegionPicker(
    rows: List<RegionRow>,
    actions: RegionActions,
    line: @Composable (RegionRow) -> Unit,
    onClose: () -> Unit,
) {
    val outlines by produceState(emptyMap<String, List<List<Point>>>(), actions) { value = actions.outlines() }
    var chosen by rememberSaveable { mutableStateOf(rows.firstOrNull { it.here }?.entry?.id) }
    val country = (rows.firstOrNull { it.here } ?: rows.firstOrNull())?.entry?.country
    // The country of the driver as a whole, and not the driver's street.
    val focus =
        remember(outlines, country) {
            rows.filter { it.entry.country == country }.flatMap { outlines[it.entry.id].orEmpty() }.flatten()
        }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        DarkBarIcons(MaterialTheme.colorScheme.surface.luminance() > HALF_LIGHT)
        Surface(Modifier.fillMaxSize()) {
            Column {
                RegionsMap(shapesOf(outlines, rows, chosen), focus, Modifier.weight(1f)) { point -> chosen = actions.at(point) }
                Column(Modifier.navigationBarsPadding().padding(vertical = 8.dp)) {
                    // As tall with a region as with none: the map must not move under the finger.
                    Box(Modifier.heightIn(min = REGION_ROOM)) {
                        val row = rows.firstOrNull { it.entry.id == chosen }
                        if (row == null) TripLine(stringResource(R.string.regions_tap), null) else line(row)
                    }
                    TextButton(onClick = onClose, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                        Text(stringResource(R.string.close))
                    }
                }
            }
        }
    }
}

@Composable
private fun RegionsMap(
    shapes: RegionShapes,
    focus: List<Point>,
    modifier: Modifier,
    onTap: (Point) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    PlainMap(
        focus = focus,
        drawn = shapes to colors,
        draw = { style ->
            showAreas(style, "dw-regions", shapes.all, colors.onSurface)
            showAreas(style, "dw-regions-kept", shapes.kept, colors.primary, colors.primary)
            showAreas(style, "dw-regions-chosen", shapes.chosen, colors.onSurface, colors.tertiary)
        },
        onTap = onTap,
        modifier = modifier,
    )
}
