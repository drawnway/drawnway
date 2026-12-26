package app.drawnway.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.offers
import java.time.LocalDateTime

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

private const val LEAST_MAP_SHARE = 0.4f
private const val LARGE_TEXT = 1.15f

/** Where along its height the shade over the last line covers it. */
private const val SOLID_FROM = 0.6f

/** With more offers than this over the ways to start, those would be out of reach. */
private const val MOST_OFFERS = 1

/** The least height of a window, in dp, that holds the map and every row of the first screen. */
private const val HOME_WINDOW = 800

/**
 * Whether the first screen scrolls as a whole. In a low window or with large text its rows and
 * buttons do not fit under the map, and the last ones would be out of reach.
 */
internal fun homeScrolls(
    windowDp: Int,
    fontScale: Float,
    beside: Boolean,
    offers: Int = 0,
): Boolean = !beside && (windowDp < HOME_WINDOW || fontScale > LARGE_TEXT || offers > MOST_OFFERS)

/** The one time the first screen goes by: read apart, what it offers and how it is laid out could disagree. */
internal val LocalShownAt = compositionLocalOf<LocalDateTime> { error("no time given") }

/** Now, read again each time the app comes back or the first screen does ([atHome]): it may have been left open since the morning. */
@Composable
internal fun rememberShownAt(atHome: Boolean): LocalDateTime {
    var now by remember(atHome) { mutableStateOf(LocalDateTime.now()) }
    LifecycleResumeEffect(atHome) {
        now = LocalDateTime.now()
        onPauseOrDispose { }
    }
    return now
}

@Composable
internal fun UiState.homeScrolls(): Boolean {
    val config = LocalConfiguration.current
    return homeScrolls(config.screenHeightDp, LocalDensity.current.fontScale, LocalPanelBeside.current, offers(LocalShownAt.current))
}

/** What a panel scrolls above the buttons that stay in view. An arrow over its end tells of what is still below. */
@Composable
internal fun ColumnScope.ScrollsAbove(content: @Composable ColumnScope.() -> Unit) {
    val pinned = LocalPanelPinned.current
    val scroll = rememberScrollState()
    // One place for the content whichever way the phone is held: moved to another, it would lose
    // what is open in it and what was typed.
    Box(if (pinned) Modifier.weight(1f, fill = false) else Modifier) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = (if (pinned) Modifier.verticalScroll(scroll) else Modifier).fillMaxWidth(),
            content = content,
        )
        if (pinned && scroll.canScrollForward) MoreBelow(Modifier.align(Alignment.BottomCenter))
    }
}

/** Only drawn: a touch goes to what is under it. */
@Composable
private fun MoreBelow(modifier: Modifier) {
    val panel = MaterialTheme.colorScheme.surface
    Icon(
        painterResource(R.drawable.ic_down),
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier =
            modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(0f to Color.Transparent, SOLID_FROM to panel))
                .padding(top = 20.dp)
                .height(24.dp),
    )
}
