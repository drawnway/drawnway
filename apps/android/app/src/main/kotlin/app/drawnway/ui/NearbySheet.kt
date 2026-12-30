package app.drawnway.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.drawnway.LoadedRoute
import app.drawnway.NearbyDetail
import app.drawnway.NearbyState
import app.drawnway.NearbyTarget
import app.drawnway.PlacePin
import app.drawnway.R
import app.drawnway.core.NearbyKind
import app.drawnway.core.NearbyPlace
import app.drawnway.core.ParkingKind
import app.drawnway.core.RestStop
import app.drawnway.details
import app.drawnway.on

private val TARGET_HEIGHT = 56.dp
private val ROW_HEIGHT = 64.dp
private const val ROWS_SHOWN = 5

/** What the lists of places beside the route can be told to do. */
class NearbyActions(
    val show: () -> Unit,
    val pick: (NearbyTarget) -> Unit,
    val focus: (NearbyPlace) -> Unit,
    val close: () -> Unit,
    /** Lists the places to take a break at ahead. */
    val showRest: () -> Unit,
    val closeRest: () -> Unit,
    /** Shows one of them on the map, under the name given. */
    val focusRest: (RestStop, String) -> Unit = { _, _ -> },
    /** Ends the trip at a car park, with the others to try and how many stops are still ahead. */
    val park: (PlacePin, List<PlacePin>, Int) -> Unit = { _, _, _ -> },
    val nextLot: (Int) -> Unit = {},
    /** Opens the calculated route selected and lists the car parks at its end. */
    val parkAtEnd: () -> Unit = {},
    /** Goes by a place first, on a calculated trip under way, given how many stops are still ahead. */
    val stopAt: (PlacePin, Int) -> Unit = { _, _ -> },
)

/** The categories, or the list of one of them. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NearbySheet(
    nearby: NearbyState,
    actions: NearbyActions,
) {
    if (!nearby.open) return
    ModalBottomSheet(onDismissRequest = actions.close) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
        ) {
            val target = nearby.target
            if (target == null) {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Categories(nearby.route, actions.pick)
                }
            } else {
                Text(
                    stringResource(target.title()),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() },
                )
                // The list gives way, so the button under it keeps its height in a low window.
                Answer(nearby, target, actions, Modifier.weight(1f, fill = false))
                if (target != NearbyTarget.Destination) {
                    TextButton(onClick = actions.show, modifier = Modifier.heightIn(min = TARGET_HEIGHT)) {
                        Text(stringResource(R.string.back))
                    }
                }
            }
        }
    }
}

/** The list in the panel, before a trip. A sheet over the screen would keep the map it is about from being moved. */
@Composable
internal fun ColumnScope.NearbyPanel(
    nearby: NearbyState,
    actions: NearbyActions,
) {
    val target = nearby.target ?: return
    BackHandler(onBack = actions.close)
    ScrollsAbove {
        Text(
            stringResource(target.title()),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading() },
        )
        Answer(nearby, target, actions)
    }
    TextButton(onClick = actions.close, modifier = Modifier.heightIn(min = TARGET_HEIGHT)) { Text(stringResource(R.string.close)) }
}

@Composable
private fun Categories(
    route: LoadedRoute?,
    pick: (NearbyTarget) -> Unit,
) {
    NearbyTarget.entries.filter { it != NearbyTarget.Destination }.forEach { target ->
        FilledTonalButton(onClick = { pick(target) }, modifier = Modifier.fillMaxWidth().heightIn(min = TARGET_HEIGHT)) {
            Text(stringResource(target.on(route).title()), style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun Answer(
    nearby: NearbyState,
    target: NearbyTarget,
    actions: NearbyActions,
    list: Modifier = Modifier,
) {
    when {
        nearby.asking -> {
            CircularProgressIndicator(Modifier.padding(16.dp))
        }

        nearby.failed -> {
            Text(stringResource(R.string.nearby_failed))
            Button(onClick = { actions.pick(target) }, modifier = Modifier.heightIn(min = TARGET_HEIGHT)) {
                Text(stringResource(R.string.nearby_retry))
            }
        }

        nearby.places.isEmpty() -> {
            Text(stringResource(R.string.nearby_none))
        }

        else -> {
            LazyColumn(list.heightIn(max = ROW_HEIGHT * ROWS_SHOWN)) {
                items(nearby.places) { place -> PlaceRow(place, target, nearby.openNow[place.position]) { actions.focus(place) } }
            }
        }
    }
}

@Composable
private fun PlaceRow(
    place: NearbyPlace,
    target: NearbyTarget,
    open: Boolean?,
    onClick: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.Start,
        modifier = Modifier.fillMaxWidth().heightIn(min = ROW_HEIGHT).clickable(onClick = onClick),
    ) {
        Text(nearbyName(place), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            text = nearbyLine(place, target, open),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Its name, or the word for what it is. */
@Composable
internal fun nearbyName(place: NearbyPlace): String =
    place.name ?: stringResource(
        when (place.kind) {
            NearbyKind.FUEL -> R.string.nearby_a_fuel
            NearbyKind.CHARGING -> R.string.nearby_a_charging
            NearbyKind.PARKING -> R.string.nearby_a_parking
            NearbyKind.FOOD -> R.string.nearby_a_food
        },
    )

/** How far it is, then what else is known of it. */
@Composable
internal fun nearbyLine(
    place: NearbyPlace,
    target: NearbyTarget,
    open: Boolean? = null,
): String {
    val distance = rememberDistanceText(place.distanceM)
    val details = place.details(target, open).map { detailText(it) }
    return (listOf(distance) + details + listOfNotNull(chargerText(place))).joinToString(" · ")
}

@Composable
private fun detailText(detail: NearbyDetail): String =
    when (detail) {
        is NearbyDetail.Off -> stringResource(R.string.nearby_off, rememberDistanceText(detail.meters))
        is NearbyDetail.Fee -> stringResource(if (detail.paid) R.string.nearby_paid else R.string.nearby_free)
        is NearbyDetail.Built -> stringResource(detail.kind.label())
        is NearbyDetail.Capacity -> pluralStringResource(R.plurals.nearby_capacity, detail.cars, detail.cars)
        is NearbyDetail.Hours -> stringResource(if (detail.open) R.string.place_open else R.string.place_closed)
    }

@StringRes
private fun ParkingKind.label(): Int =
    when (this) {
        ParkingKind.SURFACE -> R.string.nearby_surface
        ParkingKind.MULTI_STOREY -> R.string.nearby_multi_storey
        ParkingKind.UNDERGROUND -> R.string.nearby_underground
    }

@StringRes
private fun NearbyTarget.title(): Int =
    when (this) {
        NearbyTarget.Fuel -> R.string.nearby_fuel
        NearbyTarget.Charging -> R.string.nearby_charging
        NearbyTarget.Parking -> R.string.nearby_parking
        NearbyTarget.Food -> R.string.nearby_food
        NearbyTarget.Destination -> R.string.nearby_destination
    }
