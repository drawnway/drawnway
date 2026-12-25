package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.drawnway.AreaDraft
import app.drawnway.AreaProblem
import app.drawnway.AreaShape
import app.drawnway.MAX_CORNERS
import app.drawnway.MIN_CORNERS
import app.drawnway.R
import app.drawnway.RefusedListEditor
import app.drawnway.core.Point
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedPlace
import org.maplibre.android.maps.MapLibreMap

private val RADII_M = listOf(50, 100, 250, 500, 1000)

/** The areas of the list that are switched on, as their corners. */
internal fun areasOf(entries: List<RefusedEntry>): List<List<Point>> =
    entries.filter { it.enabled }.mapNotNull { (it.place as? RefusedPlace.Area)?.corners }

/** Draws an area: its corners one tap at a time, or a circle of a size. */
@Composable
internal fun RefusedAreaScreen(
    editor: RefusedListEditor,
    draft: AreaDraft,
    entries: List<RefusedEntry>,
) {
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    // Where the map starts. Later taps move the circle, not the map.
    val focus = remember { listOfNotNull(draft.center) }
    val problem = remember(draft) { editor.areaProblem(draft) }
    val polygon = draft.polygon()
    val tap = { at: Point -> editor.drawArea { it.tap(at) } }
    val drawing =
        RefusedDrawing(
            areas = areasOf(entries) + listOf(polygon),
            // With fewer than three corners there is no area yet to show the sides of.
            path = if (draft.shape == AreaShape.Corners && polygon.size < MIN_CORNERS) polygon else emptyList(),
            dots = if (draft.shape == AreaShape.Corners) polygon else listOfNotNull(draft.center),
        )
    RefusedEditScreen(
        title = stringResource(R.string.refused_list_add_area),
        onBack = editor::back,
        map = { room -> RefusedMap(drawing, focus, tap, { map = it }, room) },
        footer = {
            AreaNews(draft, problem)
            AreaButtons(
                editor,
                draft,
                canSave = polygon.size >= MIN_CORNERS && problem?.canBeSaved != false,
            ) { middleOf(map)?.let(tap) }
        },
    ) { ShapeChoices(editor, draft) }
}

@Composable
private fun AreaButtons(
    editor: RefusedListEditor,
    draft: AreaDraft,
    canSave: Boolean,
    onAddMiddle: () -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
    ) {
        Button(onClick = onAddMiddle, enabled = !draft.full, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.refused_list_add_middle))
        }
        if (draft.shape == AreaShape.Corners) {
            OutlinedButton(
                onClick = { editor.drawArea(AreaDraft::undo) },
                enabled = draft.corners.isNotEmpty(),
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.draw_undo)) }
        }
        Button(onClick = editor::saveArea, enabled = canSave, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.save))
        }
    }
}

@Composable
private fun ShapeChoices(
    editor: RefusedListEditor,
    draft: AreaDraft,
) {
    Column(Modifier.selectableGroup()) {
        Choice(stringResource(R.string.refused_list_corners), draft.shape == AreaShape.Corners) {
            editor.drawArea { it.copy(shape = AreaShape.Corners) }
        }
        Choice(stringResource(R.string.refused_list_circle), draft.shape == AreaShape.Circle) {
            editor.drawArea { it.copy(shape = AreaShape.Circle) }
        }
    }
    if (draft.shape != AreaShape.Circle) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(horizontal = 24.dp)) {
        for (radius in RADII_M) {
            val size = stringResource(R.string.refused_list_radius, rememberDistanceText(radius.toDouble()))
            FilterChip(
                selected = draft.radiusM == radius,
                onClick = { editor.drawArea { it.copy(radiusM = radius) } },
                label = { Text(size) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }
}

/**
 * What to do next, or why the area is not taken. Never empty: a line that went away would move
 * the map under the next tap.
 */
@Composable
private fun AreaNews(
    draft: AreaDraft,
    problem: AreaProblem?,
) {
    val news =
        when {
            problem == AreaProblem.CrossesItself -> stringResource(R.string.refused_list_crosses)
            problem == AreaProblem.TooLarge -> stringResource(R.string.refused_list_too_large)
            problem == AreaProblem.OnlyTold -> stringResource(R.string.refused_list_only_told)
            problem != null -> stringResource(R.string.refused_list_bad_area)
            draft.full -> stringResource(R.string.refused_list_full_corners, MAX_CORNERS)
            draft.shape == AreaShape.Circle -> stringResource(R.string.refused_list_tap_center)
            else -> stringResource(R.string.refused_list_tap_corners, MIN_CORNERS)
        }
    Status(news, isError = problem?.canBeSaved == false)
}
