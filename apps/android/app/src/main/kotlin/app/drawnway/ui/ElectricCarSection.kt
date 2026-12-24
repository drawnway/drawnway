package app.drawnway.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.drawnway.BatteryMeasure
import app.drawnway.ElectricCar
import app.drawnway.Preferences
import app.drawnway.R
import java.text.DecimalFormat

private const val TYPED_LIMIT = 6

/** The battery of an electric car, for its range to be told on each route. */
@Composable
internal fun ElectricCarSection(
    preferences: Preferences,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    val car = preferences.electricCar
    val edit = { next: (ElectricCar) -> ElectricCar -> change { it.copy(electricCar = next(it.electricCar)) } }
    GroupTitle(stringResource(R.string.electric_title))
    SwitchRow(stringResource(R.string.electric_on), car.on) { on -> edit { it.copy(on = on) } }
    if (!car.on) return
    for (measure in BatteryMeasure.entries) {
        BatteryField(measure, car.measures[measure]) { value -> edit { it.with(measure, value) } }
    }
    Note(stringResource(R.string.electric_note))
}

@Composable
private fun BatteryField(
    measure: BatteryMeasure,
    kept: Double?,
    onChange: (Double?) -> Unit,
) {
    val format = remember { DecimalFormat("0.##") }
    // The field keeps what is typed, also while it is not yet a number that can be.
    var typed by remember { mutableStateOf(kept?.let(format::format).orEmpty()) }
    val read = { text: String ->
        text
            .trim()
            .replace(',', '.')
            .toDoubleOrNull()
            ?.takeIf { it in measure.range }
    }
    val wrong = typed.isNotEmpty() && read(typed) == null
    val limits = stringResource(R.string.electric_range, format.format(measure.range.start), format.format(measure.range.endInclusive))
    OutlinedTextField(
        value = typed,
        onValueChange = { next ->
            typed = next.take(TYPED_LIMIT)
            onChange(read(typed))
        },
        label = { Text(stringResource(measure.label)) },
        isError = wrong,
        supportingText = if (wrong) ({ Text(limits) }) else null,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
    )
}
