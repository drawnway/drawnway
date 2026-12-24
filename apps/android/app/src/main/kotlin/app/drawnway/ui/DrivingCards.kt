package app.drawnway.ui

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import app.drawnway.UiState
import app.drawnway.core.DriveState
import kotlinx.coroutines.flow.StateFlow

/** What stands over the map while a trip runs: the turn with its junction, the way back and an alert. */
@Composable
internal fun ColumnScope.DrivingCards(
    state: UiState,
    drive: StateFlow<DriveState?>,
    trip: TripActions,
    /** The junction to draw, or null when the driver wants none. */
    junction: JunctionState?,
) {
    DriveBanner(drive, trip.repeat, toPlace = state.route?.toPlace != null, junction, state.preferences.clearColors)
    WayBackOffer(drive, trip.wayBack)
    RoadAlertCard(drive, Modifier.align(Alignment.Start))
}
