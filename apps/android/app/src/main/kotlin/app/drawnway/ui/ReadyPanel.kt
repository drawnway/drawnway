package app.drawnway.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.drawnway.LoadedRoute
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.core.Forbidden
import app.drawnway.floodsNow
import app.drawnway.forbidden
import app.drawnway.hoursAtTheEnd
import app.drawnway.mayStart
import app.drawnway.ownRoutes
import app.drawnway.planToChooseAgain
import app.drawnway.question
import app.drawnway.tollsNow

/** A route before it is driven: what is known of it scrolls, and the way to start it stays in view. */
@Composable
internal fun ColumnScope.ReadyPanel(
    route: LoadedRoute?,
    state: UiState,
    actions: PanelActions,
) {
    val question = state.question()
    val chosen = rememberSaveable(question) { mutableStateOf(emptySet<Int>()) }
    val asked = remember(question, chosen) { Asked(question, chosen) }
    if (route != null) {
        ScrollsAbove {
            RouteSummary(route, rememberDistanceText(route.lengthMeters))
            RouteAnswer(route, state, actions.library.line.charge)
            FloodRow(state.floodsNow)
            if (route.calculated) HoursAtTheEnd(state.hoursAtTheEnd(), route.seconds ?: state.plan.chosen?.timeS)
            // What asks for a decision comes before what is only offered.
            val decides = question.isNotEmpty()
            if (decides) CheckedRouteRows(route, state, asked, actions.places.roads, actions.library.check)
            JoinRow(route, actions.library.wayTo)
            CompareWithCalculated(route, state.ownRoutes, actions.library.tools)
            if (!decides) CheckedRouteRows(route, state, asked, actions.places.roads, actions.library.check)
            RouteDetails(route) { DetailRows(route, state, actions) }
        }
    }
    val forbidden = state.forbidden()
    forbidden.text()?.let { Said(stringResource(it), failed = true) }
    StartRow(
        label = stringResource(if (asked.forbidden) asked.label else R.string.start),
        onStart = if (asked.forbidden) ({ actions.library.check.recalculate(asked.wanted) }) else actions.start,
        startable = asked.forbidden || state.mayStart(),
        onSimulate = actions.demo.takeIf { route?.toPlace == null },
        simulable = !state.findingRoad,
    )
    OtherStarts(
        onChooseAnother = if (state.planToChooseAgain() == null) null else actions.places.roads.chooseAgain,
        busy = state.findingRoad,
        onClose = actions.library.close,
    )
}

@Composable
private fun DetailRows(
    route: LoadedRoute,
    state: UiState,
    actions: PanelActions,
) {
    val line = actions.library.line
    if (route.toPlace == null) {
        val money = MoneyActions(state.preferences, actions.menu.change)
        KilometerCost(money)
        TollRows(route.line, state.tollsNow, line.tolls, money)
        wholeCost(route, state)?.let { SplitCost(it, route.title) }
    }
    ChargeRows(route, state.preferences.electricCar, line) { edit ->
        actions.menu.change { it.copy(electricCar = edit(it.electricCar)) }
    }
    LineRows(route, line)
    Climbs(route.line, line.heights)
    WeatherRows(route, line.weather)
    RouteMapRow(route, state, actions.library.keepOffline, actions.library.dropOffline)
}

@StringRes
private fun Forbidden.text(): Int? =
    when (this) {
        Forbidden.NONE -> null
        Forbidden.FIRST -> R.string.forbidden_first
        Forbidden.CHOOSE -> R.string.forbidden_choose
        Forbidden.UNSOLVED -> R.string.forbidden_unsolved
        Forbidden.REMAINS -> R.string.forbidden_remains
    }

@Composable
private fun RouteSummary(
    route: LoadedRoute,
    length: String,
) {
    val turns = turnsText(route.turns)
    val reversed = if (route.reversed) " · ${stringResource(R.string.reversed)}" else ""
    // A place has no length and no turns to count: what is known of the way is that no road is.
    val about = if (route.toPlace != null) stringResource(R.string.no_road_known) else "$length · $turns$reversed"
    Column {
        route.title?.let {
            Text(
                it,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
        }
        Text(
            about,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Under Start: another way to the same place, or put the route away. */
@Composable
private fun OtherStarts(
    onChooseAnother: (() -> Unit)?,
    busy: Boolean,
    onClose: () -> Unit,
) {
    // Side by side while both fit: with a large font each takes its own line, and no word is cut.
    FlowRow(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth()) {
        if (onChooseAnother != null) {
            TextButton(onClick = onChooseAnother, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.choose_another))
            }
        }
        TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.close)) }
    }
}
