package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration

/** The status bar, a turn of two lines and a row of buttons over the credit of the map. */
private const val LEAST_BUTTONS_MAP_DP = 220f

/** Two buttons at one side and one at the other, with their margins. */
private const val THREE_BUTTONS_DP = 220f

/** Whether the button of the menu is in the panel of a trip: in a low window the map may have no room for it. */
internal fun menuInTripPanel(
    windowHeightDp: Float,
    beside: Boolean,
): Boolean = !beside && windowHeightDp < LOW_TRIP_WINDOW_DP

@Composable
internal fun menuInTripPanel(): Boolean = menuInTripPanel(LocalConfiguration.current.screenHeightDp.toFloat(), LocalPanelBeside.current)

/** Opens the menu, from wherever its button is. */
internal val LocalOpenMenu = compositionLocalOf { {} }

/** How the buttons low on the map of a trip go. */
internal enum class LowButtonsPlace { Stacked, Aside, None }

/** On a map with room for the turn alone they are left out: a covered distance is worse. The menu is then in the panel. */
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
