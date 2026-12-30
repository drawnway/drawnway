package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.drawnway.LineActions
import app.drawnway.LoadedRoute
import app.drawnway.R
import app.drawnway.core.Point
import app.drawnway.splitAt

private const val NUDGE_M = 100.0

/** Whether a note can go in the file of the route. A corrected version is written again from the line, and would lose it. */
internal fun LoadedRoute.takesNotes(): Boolean = id != null && !corrected && line.size > 1 && along.size == line.size

/** [by] meters on from [atM], never off the route. */
internal fun nudged(
    atM: Double,
    by: Double,
    lengthM: Double,
): Double = (atM + by).coerceIn(0.0, lengthM)

/** Leaves a note on the route without a press on the map: a place is chosen by how far along it is. */
@Composable
internal fun NewNoteButton(
    route: LoadedRoute,
    actions: LineActions,
) {
    if (!route.takesNotes()) return
    var open by rememberSaveable(route.id) { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
        Text(stringResource(R.string.note_add))
    }
    if (open) PageDialog(onClosed = { open = false }) { close -> NotePlace(route, actions, close) }
}

@Composable
private fun NotePlace(
    route: LoadedRoute,
    actions: LineActions,
    close: () -> Unit,
) {
    val lengthM = route.along.last()
    var atM by rememberSaveable { mutableStateOf(lengthM / 2) }
    var writing by rememberSaveable { mutableStateOf(false) }
    // At its very start the line is not split, and all of it is ahead.
    val (before, after) =
        remember(route.line, atM) {
            if (atM <= 0.0) emptyList<Point>() to route.line else splitAt(route.line, route.along, atM)
        }
    val place = before.lastOrNull() ?: route.line.first()
    Column {
        PageTitle(stringResource(R.string.note_where), onBack = close)
        TwoLinesMap(before, after, Modifier.weight(1f).fillMaxWidth(), frame = route.line, mark = place)
        // In a low window the controls scroll, and the map keeps the rest.
        val most = (LocalConfiguration.current.screenHeightDp / 2).dp
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier =
                Modifier
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                    .heightIn(max = most)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            PlaceControls(atM, lengthM) { atM = it }
            PrimaryButton(stringResource(R.string.note_write), onClick = { writing = true })
        }
    }
    if (writing) {
        NoteDialog(place, actions, onDone = { writing = false }, onSaved = close, alongM = atM)
    }
}

@Composable
private fun PlaceControls(
    atM: Double,
    lengthM: Double,
    onMove: (Double) -> Unit,
) {
    val where = stringResource(R.string.along_route, rememberDistanceText(atM))
    Text(where, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    Slider(
        value = atM.toFloat(),
        onValueChange = { onMove(it.toDouble()) },
        valueRange = 0f..lengthM.toFloat(),
        modifier = Modifier.semantics { stateDescription = where },
    )
    // The slider alone moves by a twentieth of the route with a screen reader.
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((label, by) in listOf(R.string.note_before to -NUDGE_M, R.string.note_after to NUDGE_M)) {
            OutlinedButton(
                onClick = { onMove(nudged(atM, by, lengthM)) },
                modifier = Modifier.weight(1f).heightIn(min = 56.dp),
            ) { Text(stringResource(label)) }
        }
    }
}
