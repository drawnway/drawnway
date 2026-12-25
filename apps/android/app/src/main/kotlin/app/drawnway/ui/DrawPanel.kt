package app.drawnway.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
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
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.DrawTool
import app.drawnway.Drawing
import app.drawnway.DrawnLeg
import app.drawnway.R
import app.drawnway.ToolWait
import app.drawnway.canReorder
import app.drawnway.canStopMore
import app.drawnway.goRound
import app.drawnway.hasRoadAt
import app.drawnway.lengthMeters
import app.drawnway.line
import app.drawnway.returned
import app.drawnway.shifted
import app.drawnway.takingWay
import app.drawnway.toggleLock
import app.drawnway.toggleStop
import app.drawnway.waitOf
import app.drawnway.waysAt

private const val TURNED_ROUND = 180f

/** Each round trip offered leaves this far from the one before it. */
private const val NEXT_LOOP_DEG = 120.0

@Composable
internal fun DrawPanel(
    drawing: Drawing,
    actions: DrawActions,
    byHand: Boolean,
    onByHand: (Boolean) -> Unit,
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
            DrawnSoFar(drawing, actions.askAgain)
            SwitchLine(stringResource(R.string.draw_by_hand), byHand, onByHand)
            // A line drawn by hand is kept as it is drawn, roads or not.
            if (!byHand) {
                SwitchLine(stringResource(R.string.draw_follow), drawing.followRoads) { on ->
                    actions.edit { it.copy(followRoads = on) }
                }
            }
            if (drawing.trace.points.isNotEmpty()) PointRows(drawing, actions)
            DrawButtons(drawing, actions)
            if (drawing.trace.points.size >= 2 && !drawing.waiting) Climbs(drawing.trace.line(), actions.heights)
        }
    }
}

@Composable
private fun SwitchLine(
    label: String,
    on: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(value = on, role = Role.Switch, onValueChange = onChange),
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked = on, onCheckedChange = null)
    }
}

@Composable
private fun DrawButtons(
    drawing: Drawing,
    actions: DrawActions,
) {
    val tall = Modifier.heightIn(min = 48.dp)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Button(actions.addHere, enabled = drawing.canAdd, modifier = tall) { Text(stringResource(R.string.draw_add)) }
        OutlinedButton({ actions.ask(DrawQuestion.Place) }, enabled = drawing.canAdd, modifier = tall) {
            Text(stringResource(R.string.plan_add_place))
        }
        OutlinedButton({ actions.edit { it.undo() } }, enabled = drawing.canUndo, modifier = tall) {
            Text(stringResource(R.string.draw_undo))
        }
        if (drawing.canRedo) OutlinedButton({ actions.edit { it.redo() } }, tall) { Text(stringResource(R.string.plan_redo)) }
        drawing.loop?.let { loop ->
            OutlinedButton({ actions.edit { it.goRound(loop.copy(toward = loop.toward + NEXT_LOOP_DEG)) } }, tall) {
                Text(stringResource(R.string.plan_loop_other))
            }
        }
        MoreMenu(drawing, actions)
        val whole = drawing.trace.points.size >= 2 && !drawing.waiting
        Button({ actions.ask(DrawQuestion.Name) }, enabled = whole, modifier = tall) { Text(stringResource(R.string.save)) }
    }
}

@Composable
private fun MoreMenu(
    drawing: Drawing,
    actions: DrawActions,
) {
    var open by remember { mutableStateOf(false) }
    val items =
        listOf<Triple<Int, DrawTool, () -> Unit>>(
            Triple(R.string.plan_order, DrawTool.Order) { actions.ask(DrawQuestion.Order) },
            Triple(R.string.plan_return, DrawTool.Return) { actions.edit { it.returned() } },
            Triple(R.string.join_route, DrawTool.Join) { actions.edit { it.copy(asksStart = true) } },
            Triple(R.string.plan_loop, DrawTool.Loop) { actions.ask(DrawQuestion.Loop) },
        )
    Box {
        OutlinedButton({ open = true }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.plan_more)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for ((label, tool, action) in items) {
                val wait = drawing.waitOf(tool)
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(stringResource(label))
                            if (wait != null) Text(stringResource(wait.words()), style = MaterialTheme.typography.bodySmall)
                        }
                    },
                    enabled = wait == null,
                    onClick = {
                        open = false
                        action()
                    },
                )
            }
        }
    }
}

@StringRes
private fun ToolWait.words(): Int =
    when (this) {
        ToolWait.MorePoints -> R.string.draw_wait_two
        ToolWait.ThirdPoint -> R.string.draw_wait_three
        ToolWait.Full -> R.string.draw_wait_full
        ToolWait.Closed -> R.string.draw_wait_closed
        ToolWait.Locked -> R.string.draw_wait_locked
        ToolWait.Roads -> R.string.draw_wait_roads
    }

/** How much is drawn, and what became of the last leg. */
@Composable
private fun DrawnSoFar(
    drawing: Drawing,
    onAskAgain: () -> Unit,
) {
    val meters = remember(drawing.trace) { lengthMeters(drawing.trace.line()) }
    val points = drawing.trace.points.size
    val count = pluralStringResource(R.plurals.draw_points, points, points)
    // The shortest distance written is ten meters, which a single point is not.
    val about = if (points > 1) "$count · ${rememberDistanceText(meters)}" else count
    if (points > 0) Text(about, style = MaterialTheme.typography.titleMedium)
    val news =
        when {
            drawing.saveFailed -> R.string.plan_not_saved
            drawing.loopFailed -> R.string.draw_loop_failed
            drawing.waiting -> R.string.draw_finding
            drawing.unanswered -> R.string.draw_unanswered
            drawing.roadMissed || drawing.gapIsStraight -> R.string.draw_no_road
            drawing.incomplete -> R.string.record_incomplete
            else -> null
        }
    if (news != null) Text(stringResource(news), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    if (news == R.string.draw_unanswered) {
        TextButton(onClick = onAskAgain, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.nearby_retry)) }
    }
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
        val name = selected?.let(drawing.trace.spots::getOrNull)?.name
        val place = selected?.let { stringResource(R.string.draw_point, it + 1, count) }
        Text(
            text = listOfNotNull(place, name).joinToString(" · "),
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
    if (selected != null) PickedPoint(drawing, selected, actions)
}

@Composable
private fun PickedPoint(
    drawing: Drawing,
    index: Int,
    actions: DrawActions,
) {
    val spot = drawing.trace.spots.getOrNull(index) ?: return
    val free = drawing.isFree(index)
    val between = index > 0 && index < drawing.trace.spots.lastIndex
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        PointButton(R.string.draw_move, free) { actions.moveHere(index) }
        // The two ends are stops whatever they are called.
        if (between) {
            val label = if (spot.stop) R.string.plan_pass_only else R.string.plan_stop_here
            PointButton(label, spot.stop || drawing.trace.canStopMore) { actions.edit { it.toggleStop(index) } }
        }
        if (drawing.trace.spots.size > 2) {
            PointButton(R.string.plan_earlier, drawing.canReorder && index > 0) { actions.edit { it.shifted(index, -1) } }
            PointButton(R.string.plan_later, drawing.canReorder && index < drawing.trace.spots.lastIndex) {
                actions.edit { it.shifted(index, 1) }
            }
        }
        drawing.trace.legs.getOrNull(index)?.let { leg ->
            val label = if (leg.locked) R.string.plan_unlock else R.string.plan_lock
            PointButton(label, leg !is DrawnLeg.Waiting) { actions.edit { it.toggleLock(index) } }
        }
        if (drawing.hasRoadAt(index)) PointButton(R.string.draw_ways, enabled = true) { actions.compareWays(index) }
        PointButton(R.string.draw_remove, free) { actions.edit { it.remove(index) } }
    }
    drawing.waysAt(index)?.let { ways ->
        LegWayRows(ways, onRetry = { actions.compareWays(index) }) { way -> actions.edit { it.takingWay(index, way) } }
    }
}

@Composable
private fun PointButton(
    label: Int,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    TextButton(onClick, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(label)) }
}
