package app.drawnway.ui

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.askingLocationFirst
import app.drawnway.hoursOf
import app.drawnway.ownRoutes
import app.drawnway.placeText
import app.drawnway.resumableRoute

/** The list of routes in a screen that scrolls scrolls too, and is no taller than this. */
private val LIST_IN_SCROLL = 360.dp

/** Before a route is chosen: a trip to take up again, the saved routes and the way to open a file. */
@Composable
internal fun ColumnScope.IdlePanel(
    state: UiState,
    actions: PanelActions,
) {
    state.place?.let { place ->
        PlacePanel(place, state.marks, actions.places, state.plan.takesStops, state.findingRoad, state.hoursOf(place))
        return
    }
    if (state.plan.choosing || state.plan.adding) {
        RoadPlanning(state, actions.places, actions.goNow, actions.search, actions.nearby.parkAtEnd)
        return
    }
    HomePanel(state, actions)
}

/** The first screen: what waits for an answer, the ways to start and the saved routes. */
@Composable
private fun ColumnScope.HomePanel(
    state: UiState,
    actions: PanelActions,
) {
    val regions by actions.menu.offline.regions.state
        .collectAsStateWithLifecycle()
    OfflineNotice(regions.rows.any { it.keptBytes > 0 })
    TripToResume(state, actions.library)
    UsualTrip(state, actions)
    state.parked?.let {
        ParkedCarRow(it, actions.places.headFor, actions.places.forgetParked)
        WalkFromHere(it)
    }
    TrackedCarRow(state.tracker, actions.menu.tracker, actions.places.showFound)
    KeepDriven(state.driven, actions.library.keepDriven)
    QuickPlaces(state, actions.places, actions.searchFor)
    HomeWaysRow(HomeWays(actions.freeDrive, actions.openRoute, actions.library.draw, askingLocationFirst(actions.record)))
    VehicleSwitch(state.preferences, actions.menu.change)
    FrequentPlaces(state, actions.places)
    val routes = remember(state.saved) { state.ownRoutes }
    if (routes.isEmpty()) {
        // Who has routes knows where they come from. The menu keeps the way there.
        WhereToDrawButton()
        BringFolderButton(actions.library.tools)
        return
    }
    SavedRoutes(
        routes = routes,
        actions = actions.library,
        offline = rememberRouteMaps(state),
        order = state.preferences.order,
        onOrder = { order -> actions.menu.change { it.copy(order = order) } },
        modifier = if (state.homeScrolls()) Modifier.heightIn(max = LIST_IN_SCROLL) else Modifier.weight(1f, fill = false),
    )
}

/** The trip that was cut short, to take up again. */
@Composable
private fun TripToResume(
    state: UiState,
    library: LibraryActions,
) {
    val toPlace = state.resumable?.place
    val trip =
        toPlace?.let { it.name ?: placeText(it.point) }
            ?: state.resumableRoute()?.let { it.title ?: stringResource(R.string.unnamed_route) }
    if (trip != null) ResumeOffer(trip, library.resume, library.putOffTrip)
}
