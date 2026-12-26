package app.drawnway.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.drawnway.NearbyTarget
import app.drawnway.PlacePin
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.canPark
import app.drawnway.core.FoundPlace
import app.drawnway.core.NearbyPlace
import app.drawnway.core.Point
import app.drawnway.lotsAfter
import java.net.URLEncoder
import java.util.Locale

private val TARGET = 48.dp

/** What Google Maps has by the name of a car park around where it stands: the driver sees there whether it still exists. */
internal fun googleMapsAround(
    name: String,
    point: Point,
): String =
    String
        .format(Locale.ROOT, "https://www.google.com/maps/search/%s/@%.6f,%.6f,19z", URLEncoder.encode(name, "UTF-8"), point.lat, point.lng)

/**
 * The car park picked for the end of a route, in place of the route in the panel. Over the map it would cover the very
 * place it is about.
 */
@Composable
internal fun ParkingPanel(
    lot: NearbyPlace,
    state: UiState,
    actions: PanelActions,
) {
    val nearby = state.nearby
    val name = nearbyName(lot)
    val links = LocalUriHandler.current
    val context = LocalContext.current
    val back = { actions.nearby.pick(NearbyTarget.Destination) }
    BackHandler(onBack = back)
    Text(name, style = MaterialTheme.typography.titleLarge)
    Text(nearbyLine(lot, NearbyTarget.Destination, nearby.openNow[lot.position]), style = MaterialTheme.typography.bodyLarge)
    if (state.findingRoad) Working(stringResource(R.string.road_finding))
    if (state.canPark()) {
        PrimaryButton(
            stringResource(R.string.parking_here),
            {
                // The trip has not begun: every stop is still ahead, and none is counted.
                // The car park stays in the panel until the way to it is open: the old route could be started meanwhile.
                actions.nearby.park(PlacePin(lot.position, lot.name), lotsAfter(lot.position, nearby.places, nearby.openNow), 0)
            },
            enabled = !state.findingRoad,
        )
    }
    FlowRow(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth()) {
        TextButton(
            onClick = { links.openOrSay(googleMapsAround(name, lot.position), context) },
            modifier = Modifier.heightIn(min = TARGET),
        ) { Text(stringResource(R.string.parking_check_google)) }
        TextButton(onClick = back, modifier = Modifier.heightIn(min = TARGET)) { Text(stringResource(R.string.parking_other)) }
        TextButton(
            onClick = {
                actions.nearby.close()
                actions.library.close()
                actions.places.showFound(FoundPlace(name = name, detail = "", point = lot.position))
            },
            modifier = Modifier.heightIn(min = TARGET),
        ) { Text(stringResource(R.string.nearby_open)) }
        TextButton(onClick = actions.nearby.close, modifier = Modifier.heightIn(min = TARGET)) { Text(stringResource(R.string.close)) }
    }
}
