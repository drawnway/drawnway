package app.drawnway.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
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
import app.drawnway.PlateZone
import app.drawnway.R
import app.drawnway.RoadActions
import app.drawnway.RoadPlan
import app.drawnway.STOPS_TO_ORDER
import app.drawnway.UiState
import app.drawnway.aKilometer
import app.drawnway.core.Point
import app.drawnway.core.RoadChoice
import app.drawnway.floodsNow
import app.drawnway.hoursOf
import app.drawnway.placeText
import app.drawnway.planNow
import app.drawnway.recentToOffer
import app.drawnway.waypoints

private val TARGET = 56.dp
private val LIST_HEIGHT = 240.dp

/** The routes to choose among, the one selected marked, and the way to start with it. */
@Composable
internal fun RoadPreview(
    state: UiState,
    actions: RoadActions,
) {
    ParkingEnd(state.plan)
    KeepOffChips(state.preferences, state.findingRoad, state.plan.stops.size < MAX_STOPS, actions)
    if (state.plan.improving) Working(stringResource(R.string.light_looking))
    val looked = state.plan.lookedAt
    // Above the routes: below them all it is out of sight.
    StillEntered(
        state.plan.entered
            .getOrNull(state.plan.selected)
            // The row of a way looked at says itself what it goes through.
            ?.takeIf { looked == null }
            .orEmpty(),
    )
    ChoiceList(state.plan, state.preferences.unlitCounts, state.preferences.aKilometer, actions.select)
    BlockedList(state.plan, state.findingRoad, actions.look, actions.unblock)
    // What follows is about the line on the map.
    val shown = looked?.choice ?: state.plan.chosen
    CheckOnGoogle(shown?.line.orEmpty(), state.plan.stops.map { it.point })
    ClosedOnArrival(state.hoursOf(state.plan.destination), shown?.timeS ?: 0.0)
    FloodRow(state.floodsNow)
    val way = shown?.line?.let(state.plan::waypoints)
    AvoidedHereRows(state, way.orEmpty(), emptySet(), actions.lift)
    // Said by the blocked ways themselves, when there are any.
    if (state.plan.blocked.isEmpty()) AvoidCostRow(state.plan.avoidCost)
    AvoidedRows(state.plan.avoided, state.findingRoad, actions)
    AvoidedStreets(state.plan, state.findingRoad, actions)
}

/**
 * The panel while a road route is being put together: the routes to choose among, or the
 * stops and the ways to find the next one.
 */
@Composable
internal fun ColumnScope.RoadPlanning(
    state: UiState,
    places: PlaceActions,
    /** Opens the route selected and starts the trip, or a demo of it. */
    onStart: (demo: Boolean) -> Unit,
    onSearch: () -> Unit,
    onPark: () -> Unit,
) {
    val back = if (state.plan.choosing) places.roads.cancel else places.roads.backToRoute
    BackHandler(onBack = if (state.plan.looked != null) ({ places.roads.look(null) }) else back)
    if (state.findingRoad) Working(stringResource(R.string.road_finding))
    val window = LocalConfiguration.current.screenHeightDp.toFloat()
    val panel = if (LocalPanelBeside.current) window else window - leastMapDp(window, state.mapRoom().value)
    // Where they would leave nothing of the list to see, the buttons scroll with it.
    val held = keepsPinned(panel, LocalDensity.current.fontScale)
    val go = @Composable { GoButtons(state, places.roads, onStart, onPark) }
    // The buttons after it are measured first, so a long list scrolls and never pushes them out.
    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
        if (state.plan.choosing) RoadPreview(state, places.roads) else StopList(state.plan, state.findingRoad, places.roads)
        if (state.plan.choosing && !held) go()
    }
    if (state.plan.choosing && held) go()
    if (state.plan.adding) PrimaryButton(stringResource(R.string.place_find), onSearch)
}

/** Says that the routes lead to a car park, and for which place. */
@Composable
private fun ParkingEnd(plan: RoadPlan) {
    val place = plan.hunt?.place ?: return
    val lot = plan.destination ?: return
    val name = lot.name ?: stringResource(R.string.nearby_a_parking)
    Text(stringResource(R.string.parking_end, name, place.name ?: placeText(place.point)), style = MaterialTheme.typography.bodyLarge)
}

/** Under the routes to choose among, in view however many there are. */
@Composable
private fun GoButtons(
    state: UiState,
    actions: RoadActions,
    onStart: (demo: Boolean) -> Unit,
    onPark: () -> Unit,
) {
    Column {
        // With a plate to watch, the route opens first: where it may not drive is told there.
        val starts = state.preferences.watchedPlate == null
        // A way only looked at is not to be driven, and the one selected is not the one on the map.
        // While another answer is awaited the route shown is an old one, and starting on it would lose that answer.
        val ready = state.plan.lookedAt == null && !state.findingRoad
        if (state.plan.chosen != null) {
            StartRow(
                label = stringResource(if (starts) R.string.start else R.string.road_go),
                onStart = if (starts) ({ onStart(false) }) else actions.go,
                startable = ready,
                onSimulate = { onStart(true) },
                simulable = ready,
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        ) {
            if (state.preferences.offerParking && state.plan.chosen != null) {
                val label = if (state.plan.hunt == null) R.string.nearby_destination else R.string.parking_other
                ParkButton(label, onPark, enabled = ready)
            }
            TextButton(onClick = actions.cancel, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.cancel)) }
        }
    }
}

/** Under the summary of an open route: the plate warnings, then the stops when it is a road route. */
@Composable
internal fun RouteRows(
    route: LoadedRoute,
    state: UiState,
    actions: RoadActions,
    /** Asks for a way around a zone, on a route the driver brought. */
    aroundZone: ((PlateZone) -> Unit)? = null,
) {
    val plan = state.planNow()
    if (plan != null) ParkingEnd(plan)
    val replanned = { zone: PlateZone -> actions.aroundZone(zone.outline) }
    PlateRows(route, state.plateNotice, if (plan != null) replanned.takeIf { !state.findingRoad } else aroundZone)
    if (state.findingRoad) Working(stringResource(R.string.road_finding))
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
    val title = @Composable { modifier: Modifier ->
        Text(
            text = "${index + 1}. $name",
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier.semantics(mergeDescendants = true) {},
        )
    }
    val buttons = @Composable {
        StopButton(R.drawable.ic_up, stringResource(R.string.stop_move_up, name), !busy && index > 0) { actions.moveStop(index, -1) }
        StopButton(R.drawable.ic_down, stringResource(R.string.stop_move_down, name), !busy && index < last) {
            actions.moveStop(index, 1)
        }
        StopButton(R.drawable.ic_remove, stringResource(R.string.stop_remove, name), !busy) { actions.removeStop(index) }
    }
    // With no width for the name beside the three buttons, they go under it.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (stacks(maxWidth.value, LocalDensity.current.fontScale)) {
            Column {
                title(Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) { buttons() }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                title(Modifier.weight(1f))
                buttons()
            }
        }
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
    /** The route without it is being worked out. */
    finding: Boolean,
    onSkip: (Int) -> Unit,
) {
    if (left == null || left == 0u) return
    OutlinedButton(onClick = { onSkip(left.toInt()) }, enabled = !finding, modifier = Modifier.fillMaxWidth().heightIn(min = TARGET)) {
        Text(stringResource(if (finding) R.string.road_finding else R.string.stop_skip), fontSize = 18.sp)
    }
}
