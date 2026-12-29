package app.drawnway.ui

import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.drawnway.UiState
import app.drawnway.listsPlaces
import app.drawnway.pickedParking
import app.drawnway.rehearsing

// Where a layout stops being that of an upright phone. None of these may be met by a window
// from 360x640 to 412x915 dp with letters up to 1.3: there the screens look as designed.

/** Less than the panel of an upright phone has for its content. */
private const val ROOMY_PANEL_DP = 316f
private const val LARGE_FONT = 1.3f

/** Under this room for words, things side by side go one under another. */
private const val STACK_BELOW_DP = 230f

/** Under this the arrival time beside the gauges cannot be read. */
private const val STATUS_ROOM_DP = 100f

/** What the speed, the limit and the gap after them take of the head of the trip. */
private const val GAUGES_DP = 132f

/** The two round buttons there, with the gap between them. */
private const val ROUND_BUTTONS_DP = 124f

private const val LOW_TRIP_WINDOW_DP = 600f
private const val TRIP_MAP_DP = 200f

/** The turn in large letters, with a row of buttons under it that covers none of it. */
private const val LARGE_TRIP_MAP_DP = 290f

/** Whatever the map asks, the time of arrival and Stop keep the rest of the window. */
private const val TRIP_MAP_SHARE = 0.44f

/** On a map lower than this in a trip the buttons go side by side, and the name of the road has no place. */
internal const val LOW_MAP_DP = 320f

/** The status bar, a turn of two lines and a row of buttons over the credit of the map. */
private const val LEAST_BUTTONS_MAP_DP = 220f

/** Two buttons at one side and one at the other, with their margins. */
private const val THREE_BUTTONS_DP = 220f

/** The same with large letters. */
private const val LOW_MAP_LARGE_DP = 400f

/** What the padding, Start and the row under it take, at the usual letter size. */
private const val PINNED_PART_DP = 170f
private const val LEAST_SCROLL_DP = 120f

/** The panel inside its side padding, on each side. */
private const val PANEL_SIDES_DP = 40

private const val NARROW_BANNER_WINDOW_DP = 300

/** [widthDp] as words find it: large letters take as much of it as a narrower window does. */
internal fun wordRoomDp(
    widthDp: Float,
    fontScale: Float,
): Float = widthDp / fontScale.coerceAtLeast(1f)

/** Whether a panel with [widthDp] for its content has less than that of an upright phone, by size or by letters. */
internal fun isTight(
    widthDp: Float,
    fontScale: Float,
): Boolean = widthDp < ROOMY_PANEL_DP || fontScale > LARGE_FONT

internal fun stacks(
    widthDp: Float,
    fontScale: Float,
): Boolean = wordRoomDp(widthDp, fontScale) < STACK_BELOW_DP

/** How the head of the trip is laid out: the gauges, the arrival and the two round buttons. */
internal enum class TripHead { OneRow, ButtonsBelow, StatusBelow, AllBelow }

internal fun tripHead(
    widthDp: Float,
    fontScale: Float,
): TripHead =
    when {
        !isTight(widthDp, fontScale) -> TripHead.OneRow
        wordRoomDp(widthDp - GAUGES_DP, fontScale) >= STATUS_ROOM_DP -> TripHead.ButtonsBelow
        widthDp >= GAUGES_DP + ROUND_BUTTONS_DP -> TripHead.StatusBelow
        else -> TripHead.AllBelow
    }

/** What the map asks to keep during a trip, and after it, in a low window or with large letters. */
internal fun tripMapRoomDp(
    windowHeightDp: Float,
    fontScale: Float,
): Float =
    when {
        fontScale > LARGE_FONT -> LARGE_TRIP_MAP_DP
        windowHeightDp < LOW_TRIP_WINDOW_DP -> TRIP_MAP_DP
        else -> 0f
    }.coerceAtMost(windowHeightDp * TRIP_MAP_SHARE)

/** How the buttons low on the map of a trip go. */
internal enum class LowButtonsPlace { Stacked, Aside, None }

/** On a map with room for the turn alone the buttons are left out: a covered distance is worse. */
internal fun lowButtonsPlace(
    mapWidthDp: Float,
    mapHeightDp: Float,
    beside: Boolean,
): LowButtonsPlace =
    when {
        beside -> LowButtonsPlace.Aside
        mapHeightDp < LEAST_BUTTONS_MAP_DP -> LowButtonsPlace.None
        mapHeightDp < LOW_MAP_DP && mapWidthDp >= THREE_BUTTONS_DP -> LowButtonsPlace.Aside
        else -> LowButtonsPlace.Stacked
    }

/** Whether the banner says the turn in as few lines as it can: the buttons low on the map are right under it. */
internal fun crowdsBanner(
    mapHeightDp: Float,
    fontScale: Float,
): Boolean = mapHeightDp < if (fontScale > LARGE_FONT) LOW_MAP_LARGE_DP else LOW_MAP_DP

/** What [crowdsBanner] tells of the map the banner is over. */
internal val LocalBannerCrowded = compositionLocalOf { false }

/** Whether buttons held at the foot of a panel this high leave enough over them to scroll. */
internal fun keepsPinned(
    panelHeightDp: Float,
    fontScale: Float,
): Boolean = panelHeightDp - PINNED_PART_DP * fontScale.coerceAtLeast(1f) >= LEAST_SCROLL_DP

/** Whether the panel of an open route is the one with Start under what scrolls, and not one of the lists over it. */
internal fun UiState.showsReadyPanel(): Boolean = rehearsing() == null && !listsPlaces() && pickedParking() == null

/** Shrinks a distance that would be cut, where the banner has less width than on an upright phone. Null where it has it. */
@Composable
internal fun distanceAutoSize(): TextAutoSize? {
    val width = LocalConfiguration.current.screenWidthDp - PANEL_SIDES_DP
    val tight = LocalPanelBeside.current || isTight(width.toFloat(), LocalDensity.current.fontScale)
    return if (tight) TextAutoSize.StepBased(minFontSize = 12.sp, maxFontSize = 40.sp, stepSize = 1.sp) else null
}

/** The picture beside the distance, smaller where the window has no width for both. */
@Composable
internal fun bannerSignSize(): Dp = if (LocalConfiguration.current.screenWidthDp < NARROW_BANNER_WINDOW_DP) 40.dp else 64.dp
