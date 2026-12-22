package app.drawnway.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.drawnway.Hint
import app.drawnway.Phase
import app.drawnway.R

/** A window lower than this has no room for a panel under the map: a phone on its side. */
private const val LOW_WINDOW_DP = 480f

/** A window at least this wide has room for both side by side, as a tablet or an open foldable. */
private const val WIDE_WINDOW_DP = 840f
private const val PANEL_MIN_DP = 320f
private const val PANEL_MAX_DP = 420f
private const val PANEL_SHARE = 0.4f

/** Whether the panel stands beside the map. What is in it may then use the whole height. */
internal val LocalPanelBeside = staticCompositionLocalOf { false }

/**
 * Whether the panel goes beside the map in a window of this size, in dp. Under the map it
 * would leave a low window with no map at all, and a wide one with a panel stretched thin.
 * A window too narrow for both keeps the panel under the map whatever its height.
 */
internal fun panelBeside(
    widthDp: Float,
    heightDp: Float,
): Boolean = widthDp >= 2 * PANEL_MIN_DP && (heightDp < LOW_WINDOW_DP || widthDp >= WIDE_WINDOW_DP)

/**
 * The edges of the window the panel keeps clear of. Under the map it reaches both sides and the
 * bottom. Beside the map it reaches the top too, and its inner side is the map's to mind.
 */
internal fun panelInsets(beside: Boolean): WindowInsetsSides =
    if (beside) WindowInsetsSides.Vertical + WindowInsetsSides.End else WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal

/** The edges the banner and buttons over the map keep clear of. */
internal fun mapInsets(beside: Boolean): WindowInsetsSides =
    if (beside) WindowInsetsSides.Top + WindowInsetsSides.Start else WindowInsetsSides.Top + WindowInsetsSides.Horizontal

/**
 * Lets the panel scroll where it may not fit: a low window, or large text. The list of routes
 * scrolls by itself and shares the height with the buttons under it, so it is left alone.
 */
@Composable
internal fun Modifier.panelScroll(phase: Phase): Modifier = if (phase == Phase.Idle) this else verticalScroll(rememberScrollState())

/** How wide the panel beside the map is: a share of the window, within what its buttons need. */
internal fun panelWidthDp(widthDp: Float): Float = (widthDp * PANEL_SHARE).coerceIn(PANEL_MIN_DP, PANEL_MAX_DP)

/** Tells what is drawn inside which way the map and the panel are arranged. */
@Composable
private fun Placed(
    beside: Boolean,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalPanelBeside provides beside, content = content)
}

/** A tip, with the one button that puts it away for good. */
@Composable
internal fun HintNote(
    hint: Hint,
    onSeen: (Hint) -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp, top = 4.dp, bottom = 4.dp)) {
            Text(
                text = stringResource(hint.text),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f).padding(vertical = 8.dp),
            )
            TextButton(onClick = { onSeen(hint) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.hint_seen))
            }
        }
    }
}

/**
 * The map with its panel: under it on an upright phone, beside it where the window is low or
 * wide. Each is handed the room it gets.
 */
@Composable
internal fun MapAndPanel(
    map: @Composable (Modifier) -> Unit,
    panel: @Composable (Modifier) -> Unit,
) {
    // Turning the phone moves the two from one arrangement to the other. They move as they
    // are: the map is not built again, and a dialog open in the panel stays open.
    val currentMap by rememberUpdatedState(map)
    val currentPanel by rememberUpdatedState(panel)
    val movingMap = remember { movableContentOf<Modifier, Boolean> { room, beside -> Placed(beside) { currentMap(room) } } }
    val movingPanel = remember { movableContentOf<Modifier, Boolean> { room, beside -> Placed(beside) { currentPanel(room) } } }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val beside = panelBeside(maxWidth.value, maxHeight.value)
        val panelWidth = panelWidthDp(maxWidth.value).dp
        if (beside) {
            Row(Modifier.fillMaxSize()) {
                movingMap(Modifier.weight(1f).fillMaxHeight(), true)
                movingPanel(Modifier.width(panelWidth).fillMaxHeight(), true)
            }
        } else {
            // The panel sits under the map, not over it, so the map credits stay readable
            // and a route fitted to the map is never hidden behind the panel.
            Column(Modifier.fillMaxSize()) {
                movingMap(Modifier.weight(1f).fillMaxWidth(), false)
                movingPanel(Modifier.fillMaxWidth(), false)
            }
        }
    }
}
