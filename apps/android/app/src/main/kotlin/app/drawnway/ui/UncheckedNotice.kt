package app.drawnway.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.drawnway.LoadedRoute
import app.drawnway.R
import app.drawnway.RouteCheckState
import app.drawnway.canBeChecked

/** Whether [route] is one brought from outside that nothing has held against the map yet. */
internal fun RouteCheckState.leavesUnchecked(route: LoadedRoute): Boolean =
    route.canBeChecked() && of(route).check == null && of(route).busy == null

/** Said above the button that checks, until the route is checked. */
@Composable
internal fun UncheckedNotice(
    route: LoadedRoute,
    check: RouteCheckState,
) {
    if (check.leavesUnchecked(route)) Text(stringResource(R.string.route_unchecked), style = MaterialTheme.typography.bodyMedium)
}
