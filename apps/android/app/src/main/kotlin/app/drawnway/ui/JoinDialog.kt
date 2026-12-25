package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.drawnway.LoadedRoute
import app.drawnway.PlacePin
import app.drawnway.R
import app.drawnway.Spot
import app.drawnway.Trace
import app.drawnway.UiState
import app.drawnway.core.RouteJoin
import app.drawnway.joinFrom
import app.drawnway.metersBetween
import app.drawnway.nav.herePoint
import app.drawnway.nav.lastKnownPoint
import app.drawnway.picking
import app.drawnway.placeText
import app.drawnway.startsAwayFrom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Offers the way to a route whose start is somewhere else. */
@Composable
internal fun JoinRow(
    route: LoadedRoute,
    onJoin: (id: String, reversed: Boolean) -> Unit,
) {
    val context = LocalContext.current
    val away = remember(route) { route.startsAwayFrom(context.lastKnownPoint()) }
    val id = route.id
    if (!away || id == null) return
    OutlinedButton({ onJoin(id, route.reversed) }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.join_route)) }
}

/** Asks where the driver leaves from, and whether the route is driven whole or from its nearest point. */
@Composable
internal fun JoinQuestion(
    trace: Trace,
    state: UiState,
    places: DrawingPlaces,
    onDismiss: () -> Unit,
    onJoin: (Spot, RouteJoin?) -> Unit,
) {
    val context = LocalContext.current
    var place by remember { mutableStateOf<PlacePin?>(null) }
    var searching by rememberSaveable { mutableStateOf(false) }
    val here by produceState(context.lastKnownPoint()) { herePoint(context)?.let { value = it } }
    if (searching) {
        val search = remember(places) { places.actions.picking(places.read) { place = it } }
        SearchScreen(state.copy(saved = emptyList()), search, onOpenRoute = {}, onPickOnMap = {}, onDone = { searching = false })
        return
    }
    val from = place?.let { Spot(it.point, it.name) } ?: here?.let { Spot(it) }
    val join by produceState<RouteJoin?>(null, from, trace) {
        value = null
        value = from?.let { withContext(Dispatchers.Default) { trace.joinFrom(it.at) } }
    }
    var onTheWay by rememberSaveable(from?.at?.lat, from?.at?.lng) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.join_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                Text(leavingText(from, place))
                OutlinedButton({ searching = true }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.join_change)) }
                if (from != null) JoinChoices(metersBetween(from.at, trace.points.first()), join, onTheWay) { onTheWay = it }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { from?.let { onJoin(it, join.takeIf { onTheWay }) } },
                enabled = from != null,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.join_accept)) }
        },
        dismissButton = { CancelButton(onDismiss) },
    )
}

@Composable
private fun leavingText(
    from: Spot?,
    place: PlacePin?,
): String =
    when {
        from == null -> stringResource(R.string.join_no_place)
        place == null -> stringResource(R.string.join_from_here)
        else -> stringResource(R.string.join_from_place, place.name ?: placeText(place.point))
    }

@Composable
private fun JoinChoices(
    startAwayM: Double,
    join: RouteJoin?,
    onTheWay: Boolean,
    choose: (Boolean) -> Unit,
) {
    // With one way in there is nothing to choose.
    if (join == null) {
        Text(stringResource(R.string.join_whole_detail, rememberDistanceText(startAwayM)))
        return
    }
    val whole = stringResource(R.string.join_whole_detail, rememberDistanceText(startAwayM))
    val near = stringResource(R.string.join_near_detail, rememberDistanceText(join.skippedM))
    Column(Modifier.selectableGroup()) {
        ChoiceRow(stringResource(R.string.join_whole) + "\n" + whole, !onTheWay) { choose(false) }
        ChoiceRow(stringResource(R.string.join_near) + "\n" + near, onTheWay) { choose(true) }
    }
}
