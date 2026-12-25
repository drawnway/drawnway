package app.drawnway.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.drawnway.Phase
import app.drawnway.R
import app.drawnway.UiState

private val BAR_HEIGHT = 56.dp
private val BAR_MAX_WIDTH = 560.dp

/** Under the lower edge of the map: its credit, which must stay readable. */
internal val MAP_CREDIT_ROOM = 36.dp

/** The buttons over the lower edge, with the credit under them and a gap above. */
internal val HOME_BUTTONS_ROOM = BAR_HEIGHT + MAP_CREDIT_ROOM + 8.dp

/** The search over the upper edge, with a gap under it. */
internal val HOME_BAR_ROOM = BAR_HEIGHT + 8.dp

/** What the first screen leaves to the map: the search, one notice and the buttons, one under the other. */
internal val HOME_MAP_ROOM = 232.dp

/** Whether the first screen is up, with nothing chosen, looked at or being put together. */
internal fun UiState.atHome(): Boolean = phase == Phase.Idle && place == null && !plan.choosing && !plan.adding

/** The one field over the map: the menu, where to go, and saying it instead of typing. */
@Composable
internal fun HomeBar(
    onMenu: () -> Unit,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
    mic: @Composable () -> Unit = {},
) {
    Surface(shape = CircleShape, shadowElevation = 6.dp, modifier = modifier.widthIn(max = BAR_MAX_WIDTH).fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onMenu, modifier = Modifier.size(BAR_HEIGHT)) {
                Icon(painterResource(R.drawable.ic_menu), contentDescription = stringResource(R.string.menu))
            }
            Box(
                contentAlignment = Alignment.CenterStart,
                modifier = Modifier.weight(1f).heightIn(min = BAR_HEIGHT).clickable(role = Role.Button, onClick = onSearch),
            ) {
                Text(
                    stringResource(R.string.search_where),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                painterResource(R.drawable.ic_search),
                contentDescription = null,
                modifier = Modifier.clearAndSetSemantics { }.clickable(role = Role.Button, onClick = onSearch).padding(16.dp),
            )
            mic()
        }
    }
}

/** What lies over the lower edge of the map before a trip: drive with no route, and back to where I am. */
@Composable
internal fun BoxScope.HomeButtons(
    onDrive: () -> Unit,
    onLocate: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        // Above the credit of the map, which must stay readable.
        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = MAP_CREDIT_ROOM),
    ) {
        Surface(onClick = onDrive, shape = CircleShape, shadowElevation = 6.dp, modifier = Modifier.semantics { role = Role.Button }) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.heightIn(min = BAR_HEIGHT).padding(start = 16.dp, end = 20.dp),
            ) {
                Icon(painterResource(R.drawable.ic_wheel), contentDescription = null)
                Text(
                    stringResource(R.string.just_drive),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(start = 10.dp),
                )
            }
        }
        val where = stringResource(R.string.where_am_i)
        Surface(
            onClick = onLocate,
            shape = CircleShape,
            shadowElevation = 6.dp,
            modifier =
                Modifier.size(BAR_HEIGHT).semantics {
                    role = Role.Button
                    contentDescription = where
                },
        ) {
            Box(contentAlignment = Alignment.Center) { Icon(painterResource(R.drawable.ic_locate), contentDescription = null) }
        }
    }
}

/** The ways to a line of one's own: a file, drawing it, or driving it. One row, to leave the room to the routes. */
@Composable
internal fun OwnLineButtons(
    onOpen: () -> Unit,
    onDraw: () -> Unit,
    onRecord: () -> Unit,
) {
    // Side by side, large letters would break inside a word.
    if (LocalDensity.current.fontScale >= STACKED_FONT_SCALE) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            val wide = Modifier.fillMaxWidth()
            OwnLineButton(R.drawable.ic_folder, R.string.open_route, onOpen, wide)
            OwnLineButton(R.drawable.ic_draw, R.string.draw_route, onDraw, wide)
            OwnLineButton(R.drawable.ic_record, R.string.record_route, onRecord, wide)
        }
        return
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        // As tall as the one with the longest name.
        val third = Modifier.weight(1f).fillMaxHeight()
        OwnLineButton(R.drawable.ic_folder, R.string.open_route, onOpen, third)
        OwnLineButton(R.drawable.ic_draw, R.string.draw_route, onDraw, third)
        OwnLineButton(R.drawable.ic_record, R.string.record_route, onRecord, third)
    }
}

@Composable
private fun OwnLineButton(
    @DrawableRes icon: Int,
    @StringRes label: Int,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    FilledTonalButton(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
        modifier = modifier.heightIn(min = 64.dp),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(22.dp))
            Text(stringResource(label), style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
        }
    }
}

/** The mark the driver puts on a place by moving the map under it. */
@Composable
internal fun BoxScope.PickPin() {
    Icon(
        painterResource(R.drawable.ic_pin),
        contentDescription = null,
        tint = RouteViolet,
        // The tip of the pin, and not its middle, is on the place.
        modifier = Modifier.align(Alignment.Center).padding(bottom = 48.dp).size(48.dp),
    )
}

/** The panel while a place is picked by moving the map. */
@Composable
internal fun PickPanel(
    onUse: () -> Unit,
    onCancel: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.pick_move_map), style = MaterialTheme.typography.titleMedium)
        PrimaryButton(stringResource(R.string.pick_this_place), onUse)
        TextButton(onClick = onCancel, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.cancel)) }
    }
}
