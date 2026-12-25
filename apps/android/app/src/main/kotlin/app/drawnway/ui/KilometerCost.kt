package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.drawnway.FuelUse
import app.drawnway.R
import app.drawnway.UnitSystem
import app.drawnway.costPerKmOf
import app.drawnway.costText
import app.drawnway.usualFuelUse

/** What a kilometer costs the driver, typed or worked out from the use of the vehicle. */
@Composable
internal fun KilometerCost(money: MoneyActions) {
    var typing by rememberSaveable { mutableStateOf(false) }
    val units = LocalUnits.current
    val label = stringResource(if (units == UnitSystem.Imperial) R.string.trip_cost_per_mile else R.string.trip_cost_per_km)
    val price = money.preferences.tripCostPerKmMicros?.let { costText(it, units) }
    MenuRow(listOfNotNull(label, price).joinToString(" · "), onClick = { typing = true })
    if (typing) {
        CostDialog(label, price.orEmpty(), money.preferences.usualFuelUse(), onDismiss = { typing = false }) { typed ->
            typing = false
            money.change { kept ->
                // Emptied, the log stops.
                kept.copy(tripCostPerKmMicros = costPerKmOf(typed, units))
            }
        }
    }
}

@Composable
private fun CostDialog(
    label: String,
    current: String,
    usual: FuelUse,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var typed by rememberSaveable { mutableStateOf(current) }
    val wrong = typed.isNotBlank() && costPerKmOf(typed, LocalUnits.current) == null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(label) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                Amount(label, typed, wrong) { typed = it }
                Text(stringResource(R.string.trip_cost_from_now), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.fuel_work_out), style = MaterialTheme.typography.titleSmall)
                WorkedOut(usual) { typed = it }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(typed) }, enabled = !wrong) { Text(stringResource(R.string.planned_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Tells [onCost] each time the use and the price of the fuel make a cost. */
@Composable
private fun WorkedOut(
    usual: FuelUse,
    onCost: (String) -> Unit,
) {
    val units = LocalUnits.current
    var by by rememberSaveable { mutableStateOf(usual) }
    var use by rememberSaveable { mutableStateOf("") }
    var price by rememberSaveable { mutableStateOf("") }
    val tell = {
        val cost = typedPrice(use)?.let { used -> typedPrice(price)?.let { by.costPerKm(used, it) } }
        cost?.let { onCost(costText(it, units)) }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (way in FuelUse.entries) {
            FilterChip(
                selected = way == by,
                onClick = {
                    by = way
                    tell()
                },
                label = { Text(stringResource(way.label)) },
            )
        }
    }
    Amount(stringResource(by.label), use) {
        use = it
        tell()
    }
    Amount(stringResource(by.price), price) {
        price = it
        tell()
    }
}

@Composable
private fun Amount(
    label: String,
    typed: String,
    wrong: Boolean = false,
    onType: (String) -> Unit,
) {
    OutlinedTextField(
        value = typed,
        onValueChange = onType,
        label = { Text(label) },
        isError = wrong,
        supportingText = if (wrong) ({ Text(stringResource(R.string.trip_cost_wrong)) }) else null,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
    )
}
