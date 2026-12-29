package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** Lines longer than this are hard to follow. */
private val PANEL_CONTENT_MAX = 600.dp

/** What the panel is drawn on: round at the top under the map, and with the bar to pull it by when it is a [sheet]. */
@Composable
internal fun PanelSurface(
    sheet: HomeSheet?,
    modifier: Modifier,
    /** Scrolls what does not fit, under the bar. */
    scroll: Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val beside = LocalPanelBeside.current
    val pulled = sheet.takeUnless { beside }
    val shape = if (beside) RectangleShape else RoundedCornerShape(topStart = PANEL_CORNER, topEnd = PANEL_CORNER)
    Surface(shape = shape, shadowElevation = 8.dp, modifier = modifier.pulledBy(pulled)) {
        Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(panelInsets(beside)))) {
            if (pulled != null) SheetHandle(pulled)
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier =
                    Modifier
                        // Under the map of a tablet the panel is as wide as the window: its lines and buttons are not.
                        .align(Alignment.CenterHorizontally)
                        .widthIn(max = PANEL_CONTENT_MAX)
                        .fillMaxWidth()
                        .then(scroll)
                        .padding(start = 20.dp, end = 20.dp, top = if (pulled == null) 16.dp else 0.dp, bottom = 16.dp),
                content = content,
            )
        }
    }
}

/**
 * The panel under the map. The map only reaches beneath the round corners of the panel, so its
 * credits stay readable and a route fitted to it is never hidden. A [sheet] pulled above its rest
 * goes over the map, which is not drawn again at another size on every frame of it.
 */
@Composable
internal fun UnderMap(
    map: @Composable () -> Unit,
    panel: @Composable () -> Unit,
    most: Dp,
    sheet: HomeSheet?,
    range: Dp,
) {
    val rangePx = with(LocalDensity.current) { range.toPx() }
    SideEffect { sheet?.rangePx = rangePx }
    Layout(
        content = {
            Box { map() }
            Box { panel() }
        },
        modifier = Modifier.fillMaxSize(),
    ) { (mapRoom, panelRoom), room ->
        val rest = most.roundToPx()
        // Pulled up in a taller window, it would go under the status bar of this one.
        val pulled = (sheet?.pulledPx ?: 0f).coerceAtMost(rangePx.coerceAtLeast(0f)).roundToInt()
        val placed = panelRoom.measure(room.copy(minHeight = 0, maxHeight = rest + pulled))
        sheet?.takenPx = (placed.height - rest).toFloat()
        val covered = if (sheet == null) placed.height else minOf(placed.height, rest)
        val height = (room.maxHeight - covered + PANEL_CORNER.roundToPx()).coerceIn(0, room.maxHeight)
        val under = mapRoom.measure(Constraints.fixed(room.maxWidth, height))
        layout(room.maxWidth, room.maxHeight) {
            under.place(0, 0)
            placed.place(0, room.maxHeight - placed.height)
        }
    }
}

/** The round corners of a panel under the map, beneath which the map goes on. */
internal val PANEL_CORNER = 24.dp

/** What of the map is beneath the panel. */
@Composable
internal fun mapUnderPanel(): Dp = if (LocalPanelBeside.current) 0.dp else PANEL_CORNER
