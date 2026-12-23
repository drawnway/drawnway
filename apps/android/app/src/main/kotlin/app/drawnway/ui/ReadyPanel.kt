package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.drawnway.LoadedRoute
import app.drawnway.R
import app.drawnway.UiState

/** A route before it is driven: what is known of it scrolls, and the way to start it stays in view. */
@Composable
internal fun ColumnScope.ReadyPanel(
    route: LoadedRoute?,
    state: UiState,
    actions: PanelActions,
) {
    if (route != null) {
        val room = if (LocalPanelPinned.current) Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()) else Modifier
        Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = room.fillMaxWidth()) {
            RouteSummary(route, rememberDistanceText(route.lengthMeters))
            LineRows(route.notes, route.turns, actions.library.line)
            CheckedRouteRows(route, state, actions.places.roads, actions.library.check)
            RouteMapRow(route, state, actions.library.keepOffline, actions.library.dropOffline)
        }
    }
    PrimaryButton(stringResource(R.string.start), actions.start)
    OtherStarts(onChooseAnother = actions.library.close, onDemo = actions.demo.takeIf { route?.toPlace == null })
}

@Composable
private fun RouteSummary(
    route: LoadedRoute,
    length: String,
) {
    val turns = pluralStringResource(R.plurals.turns, route.turns, route.turns)
    val reversed = if (route.reversed) " · ${stringResource(R.string.reversed)}" else ""
    // A place has no length and no turns to count: what is known of the way is that no road is.
    val about = if (route.toPlace != null) stringResource(R.string.no_road_known) else "$length · $turns$reversed"
    Column {
        if (route.name != null) {
            Text(route.name, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Text(
            about,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Under Start: back to the list, or let the route drive itself. */
@Composable
private fun OtherStarts(
    onChooseAnother: () -> Unit,
    onDemo: (() -> Unit)?,
) {
    // Side by side while both fit: with a large font each takes its own line, and no word is cut.
    FlowRow(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth()) {
        TextButton(onClick = onChooseAnother, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.choose_another))
        }
        if (onDemo != null) {
            TextButton(onClick = onDemo, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.demo_drive))
            }
        }
    }
}
