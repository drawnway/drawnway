package app.drawnway.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.drawnway.Phase
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.core.Point
import app.drawnway.middle

private val BAR_HEIGHT = 56.dp
private val BAR_MAX_WIDTH = 560.dp

/** Under the lower edge of the map: its credit, which must stay readable. */
internal val MAP_CREDIT_ROOM = 36.dp

/** The buttons over the lower edge, with the credit under them and a gap above. */
internal val HOME_BUTTONS_ROOM = BAR_HEIGHT + MAP_CREDIT_ROOM + 8.dp

/** The search over the upper edge, with a gap under it. */
internal val HOME_BAR_ROOM = BAR_HEIGHT + 8.dp

/** What the first screen leaves to the map when its panel is pulled all the way up: the search. */
internal val HOME_MAP_ROOM = 132.dp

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
            mic()
        }
    }
}

/** Over the lower edge of the map before a trip: back to where I am. */
@Composable
internal fun BoxScope.LocateButton(onLocate: () -> Unit) {
    val where = stringResource(R.string.where_am_i)
    Surface(
        onClick = onLocate,
        shape = CircleShape,
        shadowElevation = 6.dp,
        modifier =
            Modifier
                .align(Alignment.BottomEnd)
                // Above the credit of the map, which must stay readable.
                .padding(end = 12.dp, bottom = creditRoom())
                .size(BAR_HEIGHT)
                .semantics {
                    role = Role.Button
                    contentDescription = where
                },
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(painterResource(R.drawable.ic_locate), contentDescription = null) }
    }
}

/** What the credit of the map takes at its foot. It grows with the letters past those [MAP_CREDIT_ROOM] was measured with. */
@Composable
private fun creditRoom(): Dp = MAP_CREDIT_ROOM + CREDIT_WORDS * (LocalDensity.current.fontScale - CREDIT_FONT_SCALE).coerceAtLeast(0f)

private val CREDIT_WORDS = 20.dp
private const val CREDIT_FONT_SCALE = 1.3f

/** What can be done with no place in mind: just driving, or a line of one's own from a file, drawn or driven. */
class HomeWays(
    val drive: () -> Unit,
    val open: () -> Unit,
    val draw: () -> Unit,
    val record: () -> Unit,
)

@Composable
internal fun HomeWaysRow(ways: HomeWays) {
    val all =
        listOf(
            Triple(R.drawable.ic_wheel, R.string.just_drive, ways.drive),
            Triple(R.drawable.ic_folder, R.string.open_route, ways.open),
            Triple(R.drawable.ic_draw, R.string.draw_route, ways.draw),
            Triple(R.drawable.ic_record, R.string.record_route, ways.record),
        )
    // Four abreast, large letters would break inside a word.
    val abreast = if (LocalDensity.current.fontScale >= STACKED_FONT_SCALE) 2 else all.size
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        for (row in all.chunked(abreast)) {
            Row(Modifier.fillMaxWidth()) {
                for ((icon, label, onClick) in row) HomeWay(icon, label, onClick, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun HomeWay(
    @DrawableRes icon: Int,
    @StringRes label: Int,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier =
            modifier
                .clip(MaterialTheme.shapes.medium)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(vertical = 6.dp, horizontal = 2.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(52.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
        ) {
            Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
        }
        Text(stringResource(label), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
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

@Composable
internal fun Picking(
    picking: PickOnMap,
    onPick: (Point) -> Unit,
) {
    BackHandler { picking.on = false }
    PickPanel(
        onUse = {
            picking.area?.let { onPick(it.middle) }
            picking.on = false
        },
        onCancel = { picking.on = false },
    )
}
