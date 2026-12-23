package app.drawnway.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.UnitSystem
import app.drawnway.VehicleMeasure
import java.math.RoundingMode

private const val TYPED_LIMIT = 9

/** The size of a van, motorhome or truck, for calculated routes it fits on. */
@Composable
internal fun LargeVehicleSection(
    preferences: Preferences,
    units: UnitSystem,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    val vehicle = preferences.largeVehicle
    GroupTitle(stringResource(R.string.large_vehicle))
    SwitchRow(stringResource(R.string.large_vehicle_on), vehicle.on) { on ->
        change { it.copy(largeVehicle = it.largeVehicle.copy(on = on)) }
    }
    if (!vehicle.on) return
    for (measure in VehicleMeasure.entries) {
        MeasureField(measure, vehicle.measures[measure], units) { value ->
            change { it.copy(largeVehicle = it.largeVehicle.with(measure, value)) }
        }
    }
    // Said out loud, so no driver believes a low bridge is being avoided when it is not.
    if (vehicle.size == null) Note(stringResource(R.string.large_vehicle_missing), MaterialTheme.colorScheme.error)
    Note(stringResource(R.string.large_vehicle_note))
}

@Composable
private fun MeasureField(
    measure: VehicleMeasure,
    kept: Double?,
    units: UnitSystem,
    onChange: (Double?) -> Unit,
) {
    // The field keeps what is typed, also while it is not yet a size. A change of units rewrites it.
    var typed by remember(units) { mutableStateOf(kept?.let { measure.shown(it, units) }.orEmpty()) }
    val unit = measure.unit(units)
    val wrong = typed.isNotEmpty() && measure.read(typed, units) == null
    // Rounded inwards, so the limits shown are themselves accepted.
    val lowest = measure.shown(measure.range.start, units, RoundingMode.CEILING)
    val highest = measure.shown(measure.range.endInclusive, units, RoundingMode.FLOOR)
    val limits = stringResource(R.string.large_vehicle_range, lowest, highest, unit)
    OutlinedTextField(
        value = typed,
        onValueChange = { next ->
            typed = next.take(TYPED_LIMIT)
            onChange(measure.read(typed, units))
        },
        label = { Text(stringResource(measure.label, unit)) },
        isError = wrong,
        supportingText = if (wrong) ({ Text(limits) }) else null,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
    )
}

/** What a switch means, in small print under it. */
@Composable
internal fun Note(
    text: String,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = color, modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
}
