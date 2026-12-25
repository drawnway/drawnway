package app.drawnway.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.MAX_VEHICLES
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.RiddenVehicle
import app.drawnway.UnitSystem
import app.drawnway.addVehicle
import app.drawnway.removeVehicle
import app.drawnway.renameVehicle
import app.drawnway.switchVehicle

/** The name of the vehicle at [index], or its number for one never named. */
@Composable
private fun vehicleLabel(
    preferences: Preferences,
    index: Int,
): String =
    preferences.garage.names
        .getOrNull(index)
        .orEmpty()
        .ifEmpty { stringResource(R.string.garage_number, index + 1) }

/** The vehicles side by side, one tap to change. Nothing for a driver with one. */
@Composable
internal fun VehicleChips(
    preferences: Preferences,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    if (preferences.garage.size < 2) return
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.selectableGroup().horizontalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp),
    ) {
        for (index in 0 until preferences.garage.size) {
            FilterChip(
                selected = index == preferences.garage.at,
                onClick = { change { it.switchVehicle(index) } },
                label = { Text(vehicleLabel(preferences, index), style = MaterialTheme.typography.titleMedium) },
                modifier = Modifier.heightIn(min = 56.dp).semantics { role = Role.RadioButton },
            )
        }
    }
}

/** The vehicle in use on the first screen, and the way to take another. Nothing for a driver with one. */
@Composable
internal fun VehicleSwitch(
    preferences: Preferences,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    if (preferences.garage.size < 2) return
    var open by rememberSaveable { mutableStateOf(false) }
    val current = vehicleLabel(preferences, preferences.garage.at)
    val description = stringResource(R.string.garage_switch, current)
    Box {
        AssistChip(
            onClick = { open = true },
            label = { Text(current) },
            modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = description },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (index in 0 until preferences.garage.size) {
                DropdownMenuItem(
                    text = { Text(vehicleLabel(preferences, index)) },
                    onClick = {
                        open = false
                        change { it.switchVehicle(index) }
                    },
                )
            }
        }
    }
}

/** The page of the vehicle in use, under the way to change to another. */
@Composable
internal fun VehiclePage(
    preferences: Preferences,
    units: UnitSystem,
    actions: MenuActions,
    lists: MenuLists,
) {
    val change = actions.change
    VehicleChips(preferences, change)
    // What is being typed in a field belongs to the vehicle it was typed for.
    key(preferences.garage.at, preferences.garage.size) {
        RiddenVehicleChoices(preferences, change)
        // Only a car can be a large one. Its size is asked for right under the choice.
        if (preferences.ridden == RiddenVehicle.Car) LargeVehicleSection(preferences, units, change)
        VehicleChoices(preferences, change)
        if (preferences.ridden != RiddenVehicle.Scooter) ElectricCarSection(preferences, change)
        PlateSection(preferences, change)
        TrackerSection(lists.tracker, actions.tracker)
    }
    GarageRows(preferences, change)
}

private enum class GarageAsk { Add, Rename, Remove }

/** Adding a vehicle, and with more than one, renaming or removing the one in use. */
@Composable
internal fun GarageRows(
    preferences: Preferences,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    var ask by rememberSaveable { mutableStateOf<GarageAsk?>(null) }
    val garage = preferences.garage
    if (garage.size < MAX_VEHICLES) MenuRow(stringResource(R.string.garage_add)) { ask = GarageAsk.Add }
    if (garage.size > 1) {
        MenuRow(stringResource(R.string.garage_rename)) { ask = GarageAsk.Rename }
        MenuRow(stringResource(R.string.garage_remove)) { ask = GarageAsk.Remove }
    }
    val dismiss = { ask = null }
    when (ask) {
        GarageAsk.Add -> {
            NameDialog(stringResource(R.string.garage_add), stringResource(R.string.garage_number, garage.size + 1), dismiss) { name ->
                dismiss()
                change { it.addVehicle(name) }
            }
        }

        GarageAsk.Rename -> {
            NameDialog(stringResource(R.string.garage_rename), vehicleLabel(preferences, garage.at), dismiss) { name ->
                dismiss()
                change { it.renameVehicle(it.garage.at, name) }
            }
        }

        GarageAsk.Remove -> {
            RemoveVehicleDialog(vehicleLabel(preferences, garage.at), dismiss) {
                dismiss()
                change { it.removeVehicle(it.garage.at) }
            }
        }

        null -> {
            Unit
        }
    }
}

@Composable
private fun RemoveVehicleDialog(
    name: String,
    onDismiss: () -> Unit,
    onRemove: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.garage_remove)) },
        text = { Text(stringResource(R.string.garage_remove_body, name)) },
        confirmButton = { TextButton(onClick = onRemove) { Text(stringResource(R.string.delete)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
