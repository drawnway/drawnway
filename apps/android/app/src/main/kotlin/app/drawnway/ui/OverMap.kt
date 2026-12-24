package app.drawnway.ui

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.drawnway.Phase
import app.drawnway.UiState
import app.drawnway.askingLocationFirst
import app.drawnway.core.DriveState
import kotlinx.coroutines.flow.StateFlow

/** What lies over the top of the map: the cards of a trip, the downloads and the places beside the way. */
@Composable
internal fun ColumnScope.OverMap(
    state: UiState,
    drive: StateFlow<DriveState?>,
    panel: PanelActions,
    junction: JunctionState,
    showJunction: Boolean,
) {
    val driving = state.phase == Phase.Driving
    if (driving && !state.paused) DrivingCards(state, drive, panel.trip, junction.takeIf { showJunction })
    // Beside the menu button outside a trip, under the banner during one, and under the search bar at home.
    val side = if (driving) 0.dp else 60.dp
    val top = if (state.atHome()) 72.dp else 0.dp
    GpsNotice(state, Modifier.padding(start = side, top = top, end = side))
    Downloads(state, Modifier.padding(start = side, top = top, end = side))
    NearbyOnMap(
        state = state,
        drive = drive,
        actions = panel.nearby,
        open = panel.places,
        closeRoute = panel.library.close,
        modifier = Modifier.align(Alignment.End),
        offerAlong = !showJunction || junction.view == null,
    )
}

/** The buttons over the map outside a trip. While driving the banner owns the top edge, and the menu is not for a moving car. */
@Composable
internal fun BoxScope.MapControls(
    state: UiState,
    panel: PanelActions,
    picking: Boolean,
    onOpenMenu: () -> Unit,
    onLocate: () -> Unit,
) {
    val insets = WindowInsets.safeDrawing.only(mapInsets(LocalPanelBeside.current))
    val edge = Modifier.windowInsetsPadding(insets).padding(12.dp)
    if (picking && state.phase == Phase.Idle) {
        PickPin()
    } else if (state.atHome()) {
        HomeBar(onOpenMenu, panel.search, edge.align(Alignment.TopCenter))
        HomeButtons(panel.freeDrive, askingLocationFirst(onLocate))
    } else if (state.phase != Phase.Driving) {
        MenuButton(onOpenMenu, edge.align(Alignment.TopStart))
    }
}
