package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.drawnway.BatteryMeasure
import app.drawnway.ElectricCar
import app.drawnway.LEAST_KW
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.RESERVE_PERCENTS
import app.drawnway.core.Plug
import java.text.DecimalFormat
import kotlin.math.roundToInt

private const val TYPED_LIMIT = 6
private const val RESERVE_STEP = 5
private const val PLUGS_A_ROW = 3

/** The battery of an electric car, for its range to be told on each route. */
@Composable
internal fun ElectricCarSection(
    preferences: Preferences,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    val car = preferences.electricCar
    val edit = { next: (ElectricCar) -> ElectricCar -> change { it.copy(electricCar = next(it.electricCar)) } }
    GroupTitleWithHelp(stringResource(R.string.electric_title), HowTo.Electric)
    SwitchRow(stringResource(R.string.electric_on), car.on) { on -> edit { it.copy(on = on) } }
    if (!car.on) return
    for (measure in BatteryMeasure.entries) {
        NumberField(stringResource(measure.label), car.measures[measure], measure.range) { value -> edit { it.with(measure, value) } }
    }
    val missing = (BatteryMeasure.entries - car.measures.keys).map { stringResource(it.label) }
    if (missing.isNotEmpty()) Note(stringResource(R.string.electric_incomplete, missing.joinToString()), MaterialTheme.colorScheme.error)
    Note(stringResource(R.string.electric_note))
    ReserveChoice(car.reservePercent) { percent -> edit { it.copy(reservePercent = percent) } }
    ReachButton(car)
    PlugChoice(car, edit)
    Learned(car.learned.size) { edit { it.copy(learned = emptyList()) } }
}

@Composable
private fun ReserveChoice(
    percent: Int,
    onChange: (Int) -> Unit,
) {
    val label = stringResource(R.string.ev_reserve, percent)
    Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = 24.dp))
    Slider(
        value = percent.toFloat(),
        onValueChange = { onChange(it.roundToInt()) },
        valueRange = RESERVE_PERCENTS.first.toFloat()..RESERVE_PERCENTS.last.toFloat(),
        steps = (RESERVE_PERCENTS.last - RESERVE_PERCENTS.first) / RESERVE_STEP - 1,
        modifier = Modifier.padding(horizontal = 24.dp).semantics { contentDescription = label },
    )
}

/** The plugs and the least power a charger must have to be offered. */
@Composable
private fun PlugChoice(
    car: ElectricCar,
    edit: ((ElectricCar) -> ElectricCar) -> Unit,
) {
    Text(stringResource(R.string.ev_plugs), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = 24.dp))
    for (row in Plug.entries.chunked(PLUGS_A_ROW)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(horizontal = 24.dp)) {
            for (plug in row) {
                val on = plug in car.plugs
                FilterChip(
                    selected = on,
                    onClick = { edit { it.copy(plugs = if (on) it.plugs - plug else it.plugs + plug) } },
                    label = { Text(stringResource(plug.label())) },
                )
            }
        }
    }
    Note(stringResource(R.string.ev_plugs_none))
    NumberField(stringResource(R.string.ev_least_kw), car.leastKw, LEAST_KW) { value -> edit { it.copy(leastKw = value) } }
}

@Composable
private fun Learned(
    trips: Int,
    onForget: () -> Unit,
) {
    if (trips == 0) return
    Note(pluralStringResource(R.plurals.ev_learned, trips, trips))
    TextButton(onForget, Modifier.padding(horizontal = 12.dp).heightIn(min = 48.dp)) { Text(stringResource(R.string.ev_forget)) }
}

@Composable
private fun NumberField(
    label: String,
    kept: Double?,
    range: ClosedFloatingPointRange<Double>,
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
            ?.takeIf { it in range }
    }
    val wrong = typed.isNotEmpty() && read(typed) == null
    val limits = stringResource(R.string.electric_range, format.format(range.start), format.format(range.endInclusive))
    OutlinedTextField(
        value = typed,
        onValueChange = { next ->
            typed = next.take(TYPED_LIMIT)
            onChange(read(typed))
        },
        label = { Text(label) },
        isError = wrong,
        supportingText = if (wrong) ({ Text(limits) }) else null,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
    )
}
