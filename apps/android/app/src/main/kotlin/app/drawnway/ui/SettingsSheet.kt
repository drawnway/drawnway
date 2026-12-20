package app.drawnway.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.AppLanguage
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.VehicleColor
import app.drawnway.VehicleShape

private val TILE_PICTURE = 64.dp

/**
 * The language and vehicle choices, in a bottom sheet.
 *
 * The opt-in is accepted because the sheet APIs are the only way to get a modal sheet in
 * Material 3 and the sheet state call below is the one its own deprecation message points to.
 * Both are used in this function alone, so a change in them has one place to fix.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    preferences: Preferences,
    onChooseLanguage: (AppLanguage?) -> Unit,
    onChooseShape: (VehicleShape) -> Unit,
    onChooseColor: (VehicleColor) -> Unit,
    onDismiss: () -> Unit,
) {
    // Open at full height: every choice is visible without a second gesture.
    val sheetState =
        rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            GroupTitle(stringResource(R.string.language))
            Column(Modifier.selectableGroup()) {
                Choice(
                    label = stringResource(R.string.language_system),
                    selected = preferences.language == null,
                    onClick = { onChooseLanguage(null) },
                )
                for (language in AppLanguage.entries) {
                    Choice(
                        label = language.nativeName,
                        selected = preferences.language == language,
                        onClick = { onChooseLanguage(language) },
                    )
                }
            }
            GroupTitle(stringResource(R.string.vehicle_icon))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.selectableGroup().fillMaxWidth().padding(horizontal = 16.dp),
            ) {
                for (shape in VehicleShape.entries) {
                    VehicleTile(
                        shape = shape,
                        color = preferences.color,
                        selected = preferences.shape == shape,
                        onClick = { onChooseShape(shape) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            GroupTitle(stringResource(R.string.vehicle_color))
            Row(
                modifier = Modifier.selectableGroup().fillMaxWidth().padding(horizontal = 16.dp),
            ) {
                for (color in VehicleColor.entries) {
                    ColorDot(
                        color = color,
                        selected = preferences.color == color,
                        onClick = { onChooseColor(color) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

/** A vehicle shape drawn in the chosen color, with its name under it. */
@Composable
private fun VehicleTile(
    shape: VehicleShape,
    color: VehicleColor,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sizePx = with(LocalDensity.current) { TILE_PICTURE.roundToPx() }
    val picture = rememberVehicleBitmap(shape, color, sizePx)
    val outline = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier =
            modifier
                .clip(RoundedCornerShape(16.dp))
                .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
                .border(if (selected) 3.dp else 1.dp, outline, RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 4.dp, vertical = 10.dp),
    ) {
        if (picture != null) {
            Image(bitmap = picture, contentDescription = null, modifier = Modifier.size(TILE_PICTURE))
        } else {
            Spacer(Modifier.size(TILE_PICTURE))
        }
        Text(stringResource(shape.label), style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
private fun ColorDot(
    color: VehicleColor,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val name = stringResource(color.label)
    val outline = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    Box(
        contentAlignment = Alignment.Center,
        // The row shares its width between the colors, so all six fit on a narrow screen.
        modifier =
            modifier
                .height(52.dp)
                .clip(RoundedCornerShape(26.dp))
                .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
                .semantics { contentDescription = name },
    ) {
        Box(
            Modifier
                .size(if (selected) 44.dp else 40.dp)
                .border(if (selected) 4.dp else 1.dp, outline, CircleShape)
                .padding(if (selected) 6.dp else 1.dp)
                .background(Color(color.argb), CircleShape),
        )
    }
}

@Composable
private fun GroupTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp).semantics { heading() },
    )
}

/** One row of a single-choice group. The whole row is the target, not only the radio. */
@Composable
private fun Choice(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
                .padding(horizontal = 24.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
    }
}
