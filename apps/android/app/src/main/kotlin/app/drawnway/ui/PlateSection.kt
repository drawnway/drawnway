package app.drawnway.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import app.drawnway.PlateCoverage
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.cleanPlate
import app.drawnway.plateInput

/** The licence plate, for the warning where it may not be driven. */
@Composable
internal fun PlateSection(
    preferences: Preferences,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    // The field keeps what is typed, spaces at the ends too, while the kept plate is the cleaned one.
    // Not saveable: saved state is written out by the system, and the plate stays out of it.
    var typed by remember { mutableStateOf(preferences.plate.orEmpty()) }
    OutlinedTextField(
        value = typed,
        onValueChange = { raw ->
            val next = plateInput(raw)
            typed = next
            change { it.copy(plate = cleanPlate(next)) }
        },
        label = { Text(stringResource(R.string.plate_label)) },
        singleLine = true,
        trailingIcon = { HelpMark(HowTo.Plate) },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
    )
    if (preferences.plate == null) return
    SwitchRow(stringResource(R.string.plate_warnings), preferences.plateWarnings) { on -> change { it.copy(plateWarnings = on) } }
    if (preferences.plateWarnings) LocalPlateCoverage.current?.let { Coverage(it) }
    TextButton(
        onClick = {
            typed = ""
            change { it.copy(plate = null, plateWarnings = true) }
        },
        modifier = Modifier.padding(horizontal = 12.dp).heightIn(min = 56.dp),
    ) {
        Text(stringResource(R.string.plate_forget))
    }
}

/** What the plate rules cover, provided with the rest of what the screen shows. */
internal val LocalPlateCoverage = compositionLocalOf<PlateCoverage?> { null }

@Composable
private fun Coverage(coverage: PlateCoverage) {
    val zones = coverage.zones
    when {
        zones == null -> Note(stringResource(R.string.plate_unread), MaterialTheme.colorScheme.error)
        zones.isNotEmpty() -> Note(stringResource(R.string.plate_covers, zones.joinToString()))
    }
}

internal fun UiState.providedPlates() = LocalPlateCoverage provides plateCoverage
