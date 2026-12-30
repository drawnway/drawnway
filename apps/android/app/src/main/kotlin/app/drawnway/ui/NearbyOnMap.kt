package app.drawnway.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ElevatedButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.LoadedRoute
import app.drawnway.NearbyState
import app.drawnway.NearbyTarget
import app.drawnway.Phase
import app.drawnway.PlacePin
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.canPark
import app.drawnway.canSkipStop
import app.drawnway.core.DriveState
import app.drawnway.core.FoundPlace
import app.drawnway.core.NearbyPlace
import app.drawnway.core.nearDestination
import app.drawnway.destination
import app.drawnway.listsPlaces
import app.drawnway.lotsAfter
import app.drawnway.offersParking
import app.drawnway.showsPlacesAlone
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private val CHIP_HEIGHT = 56.dp

/**
 * What the lists of places put over the map: the button that opens them, the offer of parking
 * near the destination, the place picked, and the sheet itself.
 */
@Composable
internal fun NearbyOnMap(
    state: UiState,
    drive: StateFlow<DriveState?>,
    actions: NearbyActions,
    open: PlaceActions,
    closeRoute: () -> Unit,
    modifier: Modifier = Modifier,
    /** False while the picture of a junction needs the room: with large text the button covers the vehicle. */
    offerAlong: Boolean = true,
) {
    val route = state.route ?: return
    if (state.phase != Phase.Ready && state.phase != Phase.Driving) return
    val nearby = state.nearby.of(route)
    // The end of the route and its car parks are on the map then, and the picked one is in the panel.
    if (!state.showsPlacesAlone()) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.End, modifier = modifier) {
            // A trip straight to a place has no line to look along.
            if (offerAlong && route.toPlace == null) Chip(R.string.nearby_along, actions.show)
            RestChip(state, route, actions)
            if (state.offersParking()) ParkingOffer(state, drive, actions)
        }
    }
    if (!state.listsPlaces()) NearbySheet(nearby, actions)
}

/** The place picked among those on the map, and what can be done with it. */
@Composable
internal fun NearbyPicked(
    state: UiState,
    drive: StateFlow<DriveState?>,
    actions: NearbyActions,
    open: PlaceActions,
    closeRoute: () -> Unit,
) {
    val route = state.route ?: return
    if (state.phase != Phase.Ready && state.phase != Phase.Driving) return
    if (state.showsPlacesAlone()) return
    val nearby = state.nearby.of(route)
    val place = nearby.focus ?: return
    val wholeScreen = LocalWholeScreen.current
    val driving = state.phase == Phase.Driving
    val found = FoundPlace(name = nearbyName(place), detail = "", point = place.position)
    val replace =
        {
            actions.close()
            closeRoute()
            open.showFound(found)
        }
    BackHandler(onBack = actions.close)
    val park =
        {
            val others = lotsAfter(place.position, nearby.places, nearby.openNow)
            actions.park(PlacePin(place.position, place.name), others, stopsLeft(drive))
            actions.close()
        }
    val parks = nearby.target == NearbyTarget.Destination && state.canPark()
    val stop =
        {
            actions.stopAt(PlacePin(place.position, found.name), stopsLeft(drive))
            actions.close()
        }
    PickedCard(
        place = place,
        nearby = nearby,
        onClose = actions.close,
        // A line that was drawn or brought in is never changed: the way there is a trip of its own.
        onOpen = { wholeScreen(replace) }.takeUnless { driving && state.canSkipStop() },
        onPark = park.takeIf { parks },
        onStop = stop.takeIf { state.canSkipStop() && !parks },
    )
}

/** The way to the rest stops ahead, offered while a break is suggested, and their list. */
@Composable
private fun RestChip(
    state: UiState,
    route: LoadedRoute,
    actions: NearbyActions,
) {
    // A place to head for has no line to look along.
    if (state.breakDue && route.toPlace == null) Chip(R.string.rest_ahead, actions.showRest)
    val rest = state.rest.of(route)
    if (rest.open) RestSheet(rest, actions.showRest, actions.closeRest, actions.focusRest)
}

private fun stopsLeft(drive: StateFlow<DriveState?>): Int = drive.value?.stopsLeft?.toInt() ?: 0

/** Where to park: with the route ready, and again close to its end, when a full car park leads to the next. */
@Composable
private fun ParkingOffer(
    state: UiState,
    drive: StateFlow<DriveState?>,
    actions: NearbyActions,
) {
    val pick = { actions.pick(NearbyTarget.Destination) }
    if (state.phase == Phase.Ready) {
        if (state.canPark()) ParkButton(R.string.nearby_destination, pick)
        return
    }

    val closeBy = remember(drive) { drive.map { it != null && nearDestination(it.remainingM) }.distinctUntilChanged() }
    val near by closeBy.collectAsStateWithLifecycle(false)
    if (!near) return
    if (state.canPark() && !state.findingRoad && state.plan.hunt
            ?.lots
            ?.isNotEmpty() == true
    ) {
        Chip(R.string.parking_next) { actions.nextLot(stopsLeft(drive)) }
    }
    ParkButton(R.string.nearby_destination, pick)
}

/** The way to the car parks, with the sign they have on the map. */
@Composable
internal fun ParkButton(
    label: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    FilledTonalButton(onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = CHIP_HEIGHT)) {
        Image(painterResource(R.drawable.ic_map_parking), contentDescription = null, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(label), textAlign = TextAlign.Center)
    }
}

@Composable
private fun Chip(
    label: Int,
    onClick: () -> Unit,
) {
    ElevatedButton(onClick = onClick, modifier = Modifier.heightIn(min = CHIP_HEIGHT)) { Text(stringResource(label)) }
}

/** The place picked from a list. [onOpen] leaves the route for the panel of the place; absent during a trip. */
@Composable
private fun PickedCard(
    place: NearbyPlace,
    nearby: NearbyState,
    onClose: () -> Unit,
    onOpen: (() -> Unit)?,
    /** Ends the trip here. Absent when the place is no car park or the route is not to be changed. */
    onPark: (() -> Unit)?,
    /** Goes by it first and then on. Absent when the route is not to be changed. */
    onStop: (() -> Unit)?,
) {
    Surface(shape = MaterialTheme.shapes.medium, shadowElevation = 4.dp) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp)) {
            Text(nearbyName(place), style = MaterialTheme.typography.titleMedium)
            val line = nearbyLine(place, nearby.target ?: NearbyTarget.Parking, nearby.openNow[place.position])
            Text(line, style = MaterialTheme.typography.bodyMedium)
            if (onPark != null) {
                FilledTonalButton(onClick = onPark, modifier = Modifier.fillMaxWidth().heightIn(min = CHIP_HEIGHT)) {
                    Text(stringResource(R.string.parking_here))
                }
            }
            if (onStop != null) {
                FilledTonalButton(onClick = onStop, modifier = Modifier.fillMaxWidth().heightIn(min = CHIP_HEIGHT)) {
                    Text(stringResource(R.string.stop_add_here))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onClose, modifier = Modifier.heightIn(min = CHIP_HEIGHT)) { Text(stringResource(R.string.close)) }
                if (onOpen != null) {
                    TextButton(onClick = onOpen, modifier = Modifier.heightIn(min = CHIP_HEIGHT)) {
                        Text(stringResource(R.string.nearby_open))
                    }
                }
            }
        }
    }
}
