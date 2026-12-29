package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** What a card at the start edge, and what is over the end one, cover on the left and on the right, in pixels. */
@Composable
internal fun sidesCovered(
    start: Dp,
    end: Dp = 0.dp,
): Pair<Int, Int> {
    val (first, last) = with(LocalDensity.current) { start.roundToPx() to end.roundToPx() }
    return if (LocalLayoutDirection.current == LayoutDirection.Rtl) last to first else first to last
}
