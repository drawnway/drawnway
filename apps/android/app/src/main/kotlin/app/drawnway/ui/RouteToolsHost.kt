package app.drawnway.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.BringProgress
import app.drawnway.R
import app.drawnway.SavedRoute
import app.drawnway.ToolScreen
import app.drawnway.UiState

/** The progress of files coming in, and the screen over the map that works on saved routes. */
@Composable
internal fun RouteToolsHost(
    state: UiState,
    library: LibraryActions,
) {
    val tools = library.tools
    val progress by tools.progress.collectAsState()
    progress?.let { BringingDialog(it, tools.stopBringing) }
    val screen by tools.screen.collectAsState()
    val shown = screen ?: return
    val close = { tools.show(null) }
    BackHandler(onBack = close)
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            ToolTitle(shown.title())
            when (shown) {
                is ToolScreen.Cut -> CutScreen(shown.id, tools)
                is ToolScreen.PickJoin -> PickRoute(state.saved, shown.first) { tools.show(ToolScreen.Join(shown.first, it)) }
                is ToolScreen.Join -> JoinScreen(shown, library)
                is ToolScreen.PickCompare -> PickRoute(state.saved, shown.first) { tools.show(ToolScreen.Compare(shown.first, it)) }
                is ToolScreen.Compare -> CompareScreen(shown, state.preferences, library)
            }
            TextButton(onClick = close, modifier = Modifier.padding(horizontal = 12.dp).heightIn(min = 48.dp)) {
                Text(stringResource(R.string.close))
            }
        }
    }
}

@Composable
private fun ToolScreen.title(): String =
    stringResource(
        when (this) {
            is ToolScreen.Cut -> R.string.tool_cut
            is ToolScreen.PickJoin, is ToolScreen.Join -> R.string.tool_join
            is ToolScreen.PickCompare, is ToolScreen.Compare -> R.string.tool_compare
        },
    )

@Composable
private fun ToolTitle(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp).semantics { heading() },
    )
}

/** The other saved routes, to take one of. */
@Composable
private fun ColumnScope.PickRoute(
    saved: List<SavedRoute>,
    first: String,
    onPick: (String) -> Unit,
) {
    val others = saved.filter { it.id != first }
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
        if (others.isEmpty()) {
            Note(stringResource(R.string.tool_no_other))
        } else {
            GroupTitle(stringResource(R.string.tool_pick_other))
        }
        for (route in others) {
            val name = route.name ?: stringResource(R.string.unnamed_route)
            MenuRow("$name · ${rememberDistanceText(route.lengthMeters)}") { onPick(route.id) }
        }
    }
}

/** How many files are in, with a way to stop. It goes away by itself. */
@Composable
private fun BringingDialog(
    progress: BringProgress,
    onStop: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(R.string.bringing_title)) },
        text = {
            Text(
                stringResource(R.string.bringing_count, progress.done, progress.total),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        },
        confirmButton = {
            TextButton(onClick = onStop, enabled = !progress.stopping, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(if (progress.stopping) R.string.bringing_stopping else R.string.bringing_stop))
            }
        },
    )
}
