package app.drawnway.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.RiddenVehicle

/** What the driver rides, so a calculated route takes only the roads it may. */
@Composable
internal fun RiddenVehicleChoices(
    preferences: Preferences,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    GroupTitle(stringResource(R.string.ridden_vehicle))
    Column(Modifier.selectableGroup()) {
        for (ridden in RiddenVehicle.entries) {
            val large = ridden == RiddenVehicle.Car && preferences.largeVehicle.on
            Choice(stringResource(ridden.label), preferences.ridden == ridden && !large) { change { it.riding(ridden) } }
            // For the roads a truck is a car with a size.
            if (ridden == RiddenVehicle.Car) {
                Choice(stringResource(R.string.ridden_truck), preferences.ridden == ridden && large) {
                    change { it.riding(ridden, large = true) }
                }
            }
        }
    }
}
