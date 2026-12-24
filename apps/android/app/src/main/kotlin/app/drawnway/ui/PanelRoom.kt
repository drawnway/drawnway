package app.drawnway.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/** The most of an upright window the panel may take when the map above it matters. */
private const val PANEL_HEIGHT_SHARE = 0.55f

/** A window lower than this has no room for a part that scrolls above buttons that stay. */
private const val PINNED_MIN_WINDOW_DP = 480f

/** With text larger than this the buttons alone fill the panel, so all of it scrolls instead. */
private const val PINNED_MAX_FONT_SCALE = 1.3f
private val LIST_HEIGHT = 260.dp

/** Whether the panel keeps its main buttons in view and scrolls only what is above them. */
internal val LocalPanelPinned = staticCompositionLocalOf { false }

/** The height a panel under the map is held to in a window this high, in dp, or null where it is not held. */
internal fun pinnedPanelDp(
    windowHeightDp: Float,
    beside: Boolean,
): Float? = if (beside || windowHeightDp < PINNED_MIN_WINDOW_DP) null else windowHeightDp * PANEL_HEIGHT_SHARE

/** Whether the buttons of a held panel leave room above them for what scrolls. */
internal fun pinsButtons(
    heldDp: Float?,
    fontScale: Float,
): Boolean = heldDp != null && fontScale <= PINNED_MAX_FONT_SCALE

/** Holds a long list to a height, unless the panel already scrolls it above its buttons. */
@Composable
internal fun Modifier.listInPanel(): Modifier =
    if (LocalPanelPinned.current) this else heightIn(max = LIST_HEIGHT).verticalScroll(rememberScrollState())

/** What the map keeps of a window this high, of the [wanted], in dp. No more than a share of a low window. */
internal fun leastMapDp(
    windowDp: Float,
    wanted: Float,
): Float = wanted.coerceAtMost(windowDp * LEAST_MAP_SHARE)

private const val LEAST_MAP_SHARE = 0.3f
private const val LARGE_TEXT = 1.3f

/**
 * Whether the first screen scrolls as a whole. With large text its buttons alone fill the window,
 * and would leave no map, and with it no menu and no search.
 */
@Composable
internal fun homeScrolls(): Boolean = !LocalPanelBeside.current && LocalDensity.current.fontScale > LARGE_TEXT
