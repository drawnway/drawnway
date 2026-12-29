package app.drawnway.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.drawnway.Hint
import app.drawnway.Phase
import app.drawnway.R
import app.drawnway.UiState

/** A window lower than this has no room for a panel under the map: a phone on its side. */
private const val LOW_WINDOW_DP = 480f

/** A window at least this wide has room for both side by side, as a tablet or an open foldable. */
private const val WIDE_WINDOW_DP = 840f
private const val PANEL_MIN_DP = 320f
private const val PANEL_MAX_DP = 420f
private const val PANEL_SHARE = 0.4f

/** A map at least this wide, under no side panel, is wider than a banner needs: a tablet held upright. */
private const val BROAD_MAP_DP = 600f
private const val BROAD_BANNER_DP = 560f
private const val SIDE_BANNER_MIN_DP = 280f
private const val SIDE_BANNER_MAX_DP = 400f
private const val SIDE_BANNER_SHARE = 0.5f

/** Less map than this beside the banner is no place for the vehicle. */
private const val FREE_MAP_MIN_DP = 160f

/** The margin around what is drawn over the map. */
internal val MAP_MARGIN = 12.dp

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
 * scrolls by itself and shares the height with the buttons under it, so it is left alone, as is
 * a panel that keeps its buttons in view.
 */
@Composable
internal fun Modifier.panelScroll(state: UiState): Modifier =
    when {
        LocalPanelPinned.current -> this
        state.phase == Phase.Idle && !(state.atHome() && state.homeScrolls()) -> this
        else -> verticalScroll(rememberScrollState())
    }

/** How wide the panel beside the map is: a share of the window, within what its buttons need. */
internal fun panelWidthDp(widthDp: Float): Float = (widthDp * PANEL_SHARE).coerceIn(PANEL_MIN_DP, PANEL_MAX_DP)

/** Where the banner and its cards go over the map. */
internal data class BannerPlace(
    /** The widest they may be, or null for the width of the map. */
    val maxWidthDp: Float?,
    /** At the start edge, leaving the rest of the map to the vehicle, not across the top. */
    val atStart: Boolean,
)

/**
 * The place of the banner over a map this wide, in dp, during a trip. Beside the panel the window
 * is low or wide: across the top the banner would reach the vehicle, so it keeps to one side.
 */
internal fun bannerPlace(
    mapWidthDp: Float,
    beside: Boolean,
): BannerPlace {
    if (!beside) return BannerPlace(BROAD_BANNER_DP.takeIf { mapWidthDp >= BROAD_MAP_DP }, atStart = false)
    val width = (mapWidthDp * SIDE_BANNER_SHARE).coerceIn(SIDE_BANNER_MIN_DP, SIDE_BANNER_MAX_DP)
    val fits = mapWidthDp - width - 2 * MAP_MARGIN.value >= FREE_MAP_MIN_DP
    return if (fits) BannerPlace(width, atStart = true) else BannerPlace(null, atStart = false)
}

/** The banner's place, and how much of the map it takes from the start edge. */
internal data class BannerFrame(
    val place: BannerPlace,
    val covered: Dp,
)

@Composable
internal fun bannerFrame(
    mapWidth: Dp,
    /** Whether the banner is up, which is when the map follows the vehicle past it. */
    shown: Boolean,
): BannerFrame {
    val beside = LocalPanelBeside.current
    val direction = LocalLayoutDirection.current
    val start =
        WindowInsets.safeDrawing
            .only(mapInsets(beside))
            .asPaddingValues()
            .calculateStartPadding(direction)
    val place = if (shown) bannerPlace((mapWidth - start).value, beside) else BannerPlace(null, atStart = false)
    val width = place.maxWidthDp?.takeIf { place.atStart }
    return BannerFrame(place, if (width == null) 0.dp else start + width.dp + MAP_MARGIN * 2)
}

/** The padding that puts the camera's focus on the vehicle, and where on the map the vehicle is. */
internal data class CameraFrame(
    val left: Int,
    val top: Int,
    val right: Int,
    /** The horizontal bias of the vehicle image, 0 at the middle of the map. */
    val vehicleBias: Float,
    /** The vertical bias of it, 1 at the bottom of the map. */
    val vehicleDrop: Float,
) {
    /** The middle of the vehicle on a map of this [size], in pixels. */
    fun vehicleAt(size: IntSize): IntOffset = IntOffset((size.width + left - right) / 2, (size.height + top) / 2)
}

/**
 * The camera of a map of this size in pixels whose vehicle has its middle [heightFraction] of the
 * way down, with [coveredPx] of its width taken from one side. On a low map the vehicle stands
 * higher, to leave [belowPx] free under it, but never above the middle.
 */
internal fun cameraFrame(
    size: IntSize,
    vehiclePx: Int,
    heightFraction: Float,
    coveredPx: Int,
    fromRight: Boolean,
    belowPx: Int = 0,
): CameraFrame {
    val lowest = size.height - vehiclePx / 2f - belowPx
    val centerY = (size.height * heightFraction).coerceAtMost(lowest)
    // Padding at the top moves the camera's focus down to that point.
    val top = (2 * centerY - size.height).toInt().coerceAtLeast(0)
    val fall = size.height - vehiclePx
    val drop = if (fall <= 0) 0f else (top.toFloat() / fall).coerceAtMost(1f)
    val room = (size.width - vehiclePx).coerceAtLeast(0)
    val covered = coveredPx.coerceIn(0, room)
    val left = if (fromRight) 0 else covered
    val right = if (fromRight) covered else 0
    val bias = if (room == 0) 0f else (left - right).toFloat() / room
    return CameraFrame(left, top, right, bias, drop)
}

/** Tells what is drawn inside which way the map and the panel are arranged. */
@Composable
private fun Placed(
    beside: Boolean,
    pinned: Boolean,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalPanelBeside provides beside, LocalPanelPinned provides pinned, content = content)
}

/** A tip, with the one button that puts it away for good. */
@Composable
internal fun HintNote(
    hint: Hint,
    onSeen: (Hint) -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp, top = 4.dp, bottom = 4.dp)) {
            Text(
                text = stringResource(hint.text, hint.control?.let { stringResource(it) }.orEmpty()),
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
    /** Whether a panel under the map leaves the map its share of the window, whatever it has to say. */
    keepMap: Boolean = false,
    /** What the map keeps of a tall window whatever the panel has to list. */
    leastMap: Dp = 0.dp,
    /** The panel under the map when it is one to pull up, over a map that keeps its size. */
    sheet: HomeSheet? = null,
    /** A trip under way or just ended: in a low window or with large letters the panel leaves the map some room. */
    underTrip: Boolean = false,
    /** The panel has Start under what scrolls: beside the map it is held there too, where there is height for it. */
    pinsStart: Boolean = false,
) {
    // Turning the phone moves the two from one arrangement to the other. They move as they
    // are: the map is not built again, and a dialog open in the panel stays open.
    val currentMap by rememberUpdatedState(map)
    val currentPanel by rememberUpdatedState(panel)
    val movingMap = remember { movableContentOf<Modifier, Boolean> { room, beside -> Placed(beside, pinned = false) { currentMap(room) } } }
    val movingPanel =
        remember {
            movableContentOf<Modifier, Boolean, Boolean> { room, beside, pinned -> Placed(beside, pinned) { currentPanel(room) } }
        }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val beside = panelBeside(maxWidth.value, maxHeight.value)
        val held = if (keepMap) pinnedPanelDp(maxHeight.value, beside) else null
        val fontScale = LocalDensity.current.fontScale
        val pinned = pinsButtons(held, fontScale)
        val pinnedBeside = pinsStart && keepsPinned(maxHeight.value, fontScale)
        val wanted = if (underTrip) tripMapRoomDp(maxHeight.value, fontScale) else leastMap.value
        val most = held?.dp ?: (maxHeight - leastMapDp(maxHeight.value, wanted).dp)
        val panelWidth = panelWidthDp(maxWidth.value).dp
        if (beside) {
            Row(Modifier.fillMaxSize()) {
                movingMap(Modifier.weight(1f).fillMaxHeight(), true)
                movingPanel(Modifier.width(panelWidth).fillMaxHeight(), true, pinnedBeside)
            }
        } else {
            val rest = minOf(most, SHEET_REST, maxHeight * SHEET_REST_SHARE)
            UnderMap(
                map = { movingMap(Modifier.fillMaxSize(), false) },
                panel = { movingPanel(Modifier.fillMaxWidth(), false, pinned) },
                most = if (sheet == null) most else rest,
                sheet = sheet,
                range = most - rest,
            )
        }
    }
}
