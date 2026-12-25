package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp

/** The height the foot and one row of the panel take, with text at its usual size. */
private val FOOT_NEEDS = 240.dp

/** A bar, a map and a panel: under the map, or beside it in a low or wide window. */
@Composable
internal fun RefusedEditScreen(
    title: String,
    onBack: () -> Unit,
    map: @Composable (Modifier) -> Unit,
    /** What is always in view under the panel, however long that is: the next step and the way to save. */
    footer: @Composable ColumnScope.() -> Unit,
    panel: @Composable ColumnScope.() -> Unit,
) {
    // Under the map the panel takes at most half the window, so large text leaves a map to tap.
    val half =
        with(LocalDensity.current) {
            LocalWindowInfo.current.containerSize.height
                .toDp()
        } / 2
    Column(Modifier.fillMaxSize()) {
        RefusedBar(title, onBack)
        // The bar already keeps clear of the top of the window.
        Column(Modifier.weight(1f).consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))) {
            MapAndPanel(
                map = map,
                panel = { room ->
                    val beside = LocalPanelBeside.current
                    // With large text in a low window the foot would leave the panel no room: it then scrolls with it.
                    val pinned = (if (beside) half * 2 else half) >= FOOT_NEEDS * LocalDensity.current.fontScale
                    Surface(shadowElevation = 8.dp, modifier = if (beside) room else room.heightIn(max = half)) {
                        Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(panelInsets(beside)))) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier =
                                    Modifier
                                        .weight(1f, fill = false)
                                        .verticalScroll(rememberScrollState())
                                        .padding(vertical = 12.dp),
                            ) {
                                panel()
                                if (!pinned) footer()
                            }
                            if (pinned) {
                                HorizontalDivider()
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.padding(vertical = 12.dp),
                                    content = footer,
                                )
                            }
                        }
                    }
                },
            )
        }
    }
}
