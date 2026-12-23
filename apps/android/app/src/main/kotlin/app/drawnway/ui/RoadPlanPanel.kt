package app.drawnway.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.drawnway.LoadedRoute
import app.drawnway.MAX_KEPT_AVOIDED
import app.drawnway.MAX_STOPS
import app.drawnway.PlacePin
import app.drawnway.R
import app.drawnway.RoadActions
import app.drawnway.RoadPlan
import app.drawnway.STOPS_TO_ORDER
import app.drawnway.UiState
import app.drawnway.core.Point
import app.drawnway.core.RoadChoice
import app.drawnway.placeText
import app.drawnway.planNow
import app.drawnway.recentToOffer

private val TARGET = 56.dp
private val LIST_HEIGHT = 240.dp

/** The routes to choose among, the one selected marked, and the way to start with it. */
@Composable
internal fun RoadPreview(
    state: UiState,
    actions: RoadActions,
) {
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        state.plan.choices.forEachIndexed { index, choice ->
            val unlit =
                state.plan.unlit
                    .getOrNull(index)
                    .takeIf { state.preferences.unlitCounts }
            ChoiceRow(choice, unlit, selected = index == state.plan.selected) { actions.select(index) }
        }
    }
    StillEntered(
        state.plan.entered
            .getOrNull(state.plan.selected)
            .orEmpty(),
    )
    val way =
        state.plan.chosen
            ?.line
            ?.let { line -> listOfNotNull(line.firstOrNull()) + state.plan.stops.map { it.point } + line.takeLast(1) }
    AvoidedHereRows(state, way.orEmpty(), emptySet(), actions.lift)
    Button(onClick = actions.go, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
        Text(stringResource(R.string.road_go), fontSize = 20.sp)
    }
    Row {
        TextButton(onClick = actions.findStop, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
            Text(stringResource(R.string.stop_add))
        }
        TextButton(onClick = actions.cancel, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
            Text(stringResource(R.string.cancel))
        }
    }
    AvoidedRows(state.plan.avoided, state.findingRoad, actions)
    AvoidedStreets(state.plan, state.findingRoad, actions)
}

@Composable
private fun ChoiceRow(
    choice: RoadChoice,
    unlit: Int?,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    val distance = rememberDistanceText(choice.lengthM)
    val duration = rememberDurationText(choice.timeS)
    val toll = stringResource(R.string.road_toll).takeIf { choice.hasToll }
    val highway = stringResource(R.string.road_highway).takeIf { choice.hasHighway }
    // Unknown is said by saying nothing.
    val crossings = unlit?.let { pluralStringResource(R.plurals.road_unlit, it, it) }
    val along =
        choice.stillAlong
            .map { it.street }
            .distinct()
            .map { stringResource(R.string.road_along, it) }
    val uses = (along + listOfNotNull(crossings, toll, highway)).joinToString(" · ")
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = if (selected) colors.secondaryContainer else colors.surfaceVariant,
        modifier = Modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton, onClick = onSelect),
    ) {
        Row(Modifier.heightIn(min = 64.dp).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = selected, onClick = null)
            Column(Modifier.padding(start = 12.dp)) {
                // A time the service did not give is left out, not shown as none.
                Text(if (choice.timeS > 0.0) "$duration · $distance" else distance, style = MaterialTheme.typography.titleMedium)
                if (uses.isNotEmpty()) Text(uses, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** On the card of a place while a road route waits for stops. */
@Composable
internal fun AddStopButton(onAdd: () -> Unit) {
    Button(onClick = onAdd, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
        Text(stringResource(R.string.stop_add_here), fontSize = 20.sp)
    }
}

/**
 * The panel while a road route is being put together: the routes to choose among, or the
 * stops and the ways to find the next one.
 */
@Composable
internal fun ColumnScope.RoadPlanning(
    state: UiState,
    places: PlaceActions,
) {
    BackHandler(onBack = if (state.plan.choosing) places.roads.cancel else places.roads.backToRoute)
    // The buttons after it are measured first, so a long list scrolls and never pushes them out.
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
        if (state.plan.choosing) RoadPreview(state, places.roads) else StopList(state.plan, state.findingRoad, places.roads)
    }
    if (state.plan.adding) PlaceEntry(state.places, recentToOffer(state.recent, state.places), places)
}

/** Under the summary of an open route: the plate warnings, then the stops when it is a road route. */
@Composable
internal fun RouteRows(
    route: LoadedRoute,
    state: UiState,
    actions: RoadActions,
) {
    PlateRows(route, state.plateNotice)
    val plan = state.planNow()
    if (route.toPlace == null && plan != null) StopList(plan, state.findingRoad, actions)
}

/** The stops in order, each to be moved or removed, and the way to add one. */
@Composable
internal fun StopList(
    plan: RoadPlan,
    busy: Boolean,
    actions: RoadActions,
) {
    // Bounded, so that eight stops leave the start button in view.
    Column(Modifier.heightIn(max = LIST_HEIGHT).verticalScroll(rememberScrollState())) {
        plan.stops.forEachIndexed { index, stop -> StopRow(stop, index, plan.stops.lastIndex, busy, actions) }
        AvoidedRows(plan.avoided, busy, actions)
        if (!plan.adding) AvoidedStreets(plan, busy, actions)
        if (plan.stops.size >= STOPS_TO_ORDER) {
            TextButton(onClick = actions.bestOrder, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = TARGET)) {
                Text(stringResource(R.string.stop_best_order))
            }
        }
        if (plan.adding) {
            OutlinedButton(onClick = actions.backToRoute, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = TARGET)) {
                Text(stringResource(R.string.stop_back))
            }
        } else if (plan.stops.size < MAX_STOPS) {
            OutlinedButton(onClick = actions.findStop, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = TARGET)) {
                Text(stringResource(R.string.stop_add))
            }
        }
    }
}

@Composable
private fun StopRow(
    stop: PlacePin,
    index: Int,
    last: Int,
    busy: Boolean,
    actions: RoadActions,
) {
    val name = stop.name ?: placeText(stop.point)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = "${index + 1}. $name",
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).semantics(mergeDescendants = true) {},
        )
        StopButton(R.drawable.ic_up, stringResource(R.string.stop_move_up, name), !busy && index > 0) { actions.moveStop(index, -1) }
        StopButton(R.drawable.ic_down, stringResource(R.string.stop_move_down, name), !busy && index < last) {
            actions.moveStop(index, 1)
        }
        StopButton(R.drawable.ic_remove, stringResource(R.string.stop_remove, name), !busy) { actions.removeStop(index) }
    }
}

/** The roads the route stays off, each to be let through again. */
@Composable
private fun AvoidedRows(
    avoided: List<Point>,
    busy: Boolean,
    actions: RoadActions,
) {
    val always = LocalAlwaysAvoided.current
    avoided.forEachIndexed { index, spot ->
        val kept = always.spots.firstOrNull { it.point == spot }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = kept?.name ?: stringResource(R.string.avoid_road_row, index + 1),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            AlwaysChip(
                kept = kept != null,
                enabled = !busy && (kept != null || always.spots.size < MAX_KEPT_AVOIDED),
                label = stringResource(R.string.avoid_always_row, index + 1),
            ) { if (kept != null) always.forget(spot) else always.keep(spot) }
            StopButton(R.drawable.ic_remove, stringResource(R.string.avoid_road_remove, index + 1), !busy) { actions.allow(index) }
        }
    }
}

@Composable
private fun StopButton(
    icon: Int,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(TARGET)) {
        Icon(painterResource(icon), contentDescription = label)
    }
}

/** On the driving panel while stops are ahead: leaves out the next one. */
@Composable
internal fun SkipStop(
    left: UInt?,
    onSkip: (Int) -> Unit,
) {
    if (left == null || left == 0u) return
    OutlinedButton(onClick = { onSkip(left.toInt()) }, modifier = Modifier.fillMaxWidth().heightIn(min = TARGET)) {
        Text(stringResource(R.string.stop_skip), fontSize = 18.sp)
    }
}
