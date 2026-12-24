package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection

/** What a card at the start edge covers on the left and on the right, in pixels. */
@Composable
internal fun sidesCovered(start: Dp): Pair<Int, Int> {
    val covered = with(LocalDensity.current) { start.roundToPx() }
    return if (LocalLayoutDirection.current == LayoutDirection.Rtl) 0 to covered else covered to 0
}
