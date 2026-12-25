package app.drawnway.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.VehicleColor
import app.drawnway.VehicleLook
import app.drawnway.VehicleShape
import app.drawnway.VehicleTheme

private val TILE_PICTURE = 64.dp
private val TILE_WIDTH = 92.dp

/** The vehicle drawn on the map: its shape, its color and a decoration, each shown as it will look. */
@Composable
internal fun VehicleChoices(
    preferences: Preferences,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    val look = preferences.look
    GroupTitle(stringResource(R.string.vehicle_icon))
    TileRow {
        for (shape in VehicleShape.entries) {
            VehicleTile(look.copy(shape = shape), stringResource(shape.label), look.shape == shape) { change { it.copy(shape = shape) } }
        }
    }
    GroupTitle(stringResource(R.string.vehicle_color))
    Row(modifier = Modifier.selectableGroup().fillMaxWidth().padding(horizontal = 16.dp)) {
        for (color in VehicleColor.entries) {
            ColorDot(
                color = color,
                selected = preferences.color == color,
                onClick = { change { it.copy(color = color) } },
                modifier = Modifier.weight(1f),
            )
        }
    }
    GroupTitle(stringResource(R.string.vehicle_theme))
    TileRow {
        for (theme in VehicleTheme.entries) {
            VehicleTile(look.copy(theme = theme), stringResource(theme.label), look.theme == theme) {
                change { it.copy(decoration = theme) }
            }
        }
    }
}

/** One choice out of a row of pictures that scrolls sideways, so each stays large enough to tell apart. */
@Composable
private fun TileRow(tiles: @Composable () -> Unit) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.selectableGroup().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
    ) {
        tiles()
    }
}

/** A vehicle as it would be drawn, with the name of the choice under it. */
@Composable
private fun VehicleTile(
    look: VehicleLook,
    name: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val sizePx = with(LocalDensity.current) { TILE_PICTURE.roundToPx() }
    val picture = rememberVehicleBitmap(look, sizePx)
    val outline = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier =
            Modifier
                .width(TILE_WIDTH)
                .clip(MaterialTheme.shapes.medium)
                .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
                .border(if (selected) 3.dp else 1.dp, outline, MaterialTheme.shapes.medium)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 4.dp, vertical = 10.dp),
    ) {
        if (picture != null) {
            Image(bitmap = picture, contentDescription = null, modifier = Modifier.size(TILE_PICTURE))
        } else {
            Spacer(Modifier.size(TILE_PICTURE))
        }
        // A long name wraps under its picture instead of being cut.
        Text(name, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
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
