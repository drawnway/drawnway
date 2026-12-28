package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.drawnway.CutProblem
import app.drawnway.R
import app.drawnway.RouteLine
import app.drawnway.RouteToolActions
import app.drawnway.ToolScreen
import app.drawnway.core.JoinedRoute
import app.drawnway.splitAt
import kotlinx.coroutines.launch

private const val MAP_SHARE = 0.55f

/** Chooses where to cut a route, by the slider or by a tap on the map. */
@Composable
internal fun ColumnScope.CutScreen(
    id: String,
    tools: RouteToolActions,
) {
    val route by produceState<Found<RouteLine>?>(null, id) { value = Found(tools.line(id)) }
    val line = (route ?: return Loading()).value ?: return Unreadable()
    var at by rememberSaveable(id) { mutableFloatStateOf(line.lengthMeters.toFloat() / 2) }
    var failed by remember(id) { mutableStateOf<CutProblem?>(null) }
    val scope = rememberCoroutineScope()
    val parts = remember(line, at) { splitAt(line.points, line.along, at.toDouble()) }
    TwoLinesMap(parts.first, parts.second, Modifier.weight(MAP_SHARE).fillMaxWidth()) { place ->
        scope.launch {
            tools.distanceAt(line.bytes, place)?.let {
                at = it.toFloat()
                failed = null
            }
        }
    }
    ToolPanel {
        CutControls(line, at, failed) {
            at = it
            failed = null
        }
        CutButton(line, at.toDouble(), tools) { failed = it }
    }
}

@Composable
private fun CutControls(
    line: RouteLine,
    at: Float,
    failed: CutProblem?,
    onMove: (Float) -> Unit,
) {
    val where = stringResource(R.string.cut_at, rememberDistanceText(at.toDouble()))
    Text(where, style = MaterialTheme.typography.titleMedium)
    Slider(
        value = at,
        onValueChange = onMove,
        valueRange = 0f..line.lengthMeters.toFloat(),
        modifier = Modifier.semantics { stateDescription = where },
    )
    Text(stringResource(R.string.cut_help), style = MaterialTheme.typography.bodyMedium)
    val problem =
        when (failed) {
            null -> return
            CutProblem.Place -> R.string.cut_failed
            CutProblem.Storage -> R.string.cut_not_saved
        }
    Text(stringResource(problem), color = MaterialTheme.colorScheme.error)
}

@Composable
private fun CutButton(
    line: RouteLine,
    atMeters: Double,
    tools: RouteToolActions,
    onFailed: (CutProblem) -> Unit,
) {
    var busy by remember(line) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val name = line.entry.title ?: stringResource(R.string.unnamed_route)
    val names = stringResource(R.string.cut_part_name, name, 1) to stringResource(R.string.cut_part_name, name, 2)
    PrimaryButton(stringResource(R.string.cut_here), enabled = !busy, onClick = {
        busy = true
        scope.launch {
            tools.cut(line, atMeters, names)?.let(onFailed) ?: tools.show(null)
            busy = false
        }
    })
}

/** What joining the two comes to, before anything is kept. */
@Composable
internal fun ColumnScope.JoinScreen(
    screen: ToolScreen.Join,
    library: LibraryActions,
) {
    val tools = library.tools
    val routes by produceState<Found<Pair<RouteLine, RouteLine>>?>(null, screen) {
        val first = tools.line(screen.first)
        val second = tools.line(screen.second)
        value = Found(if (first == null || second == null) null else first to second)
    }
    val (first, second) = (routes ?: return Loading()).value ?: return Unreadable()
    val joined by produceState<Found<JoinedRoute>?>(null, first, second) { value = Found(tools.join(first, second)) }
    TwoLinesMap(first.points, second.points, Modifier.weight(MAP_SHARE).fillMaxWidth())
    val unnamed = stringResource(R.string.unnamed_route)
    val name = stringResource(R.string.join_name, first.entry.title ?: unnamed, second.entry.title ?: unnamed)
    ToolPanel {
        val answer = (joined ?: return@ToolPanel).value ?: return@ToolPanel UnreadableText()
        JoinAnswer(answer, name, first, tools) {
            tools.show(null)
            library.wayTo(screen.second, false)
        }
    }
}

@Composable
private fun JoinAnswer(
    joined: JoinedRoute,
    name: String,
    first: RouteLine,
    tools: RouteToolActions,
    onWayTo: () -> Unit,
) {
    var busy by remember(joined) { mutableStateOf(false) }
    var failed by remember(joined) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val gap = rememberDistanceText(joined.gapM)
    val bytes = joined.route
    if (bytes == null) {
        Text(stringResource(R.string.join_too_far, gap), style = MaterialTheme.typography.bodyLarge)
        PrimaryButton(stringResource(R.string.join_way_instead), onWayTo)
        return
    }
    if (joined.warn) Text(stringResource(R.string.join_gap, gap), style = MaterialTheme.typography.bodyLarge)
    if (failed) Text(stringResource(R.string.join_failed), color = MaterialTheme.colorScheme.error)
    PrimaryButton(stringResource(R.string.join_do), enabled = !busy, onClick = {
        busy = true
        scope.launch {
            if (tools.keepJoined(bytes, name, first.entry.folder)) tools.show(null) else failed = true
            busy = false
        }
    })
}

@Composable
private fun ColumnScope.ToolPanel(content: @Composable ColumnScope.() -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier =
            Modifier
                .weight(1f - MAP_SHARE)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
        content = content,
    )
}

/** What came of reading something: nothing in it when it could not be read. */
private class Found<T>(
    val value: T?,
)

/** Says that a route the screen needs cannot be read, in the place of its map. */
@Composable
private fun ColumnScope.Unreadable() {
    Column(Modifier.weight(1f).padding(horizontal = 20.dp)) { UnreadableText() }
}

@Composable
private fun UnreadableText() {
    Text(stringResource(R.string.tool_unreadable), color = MaterialTheme.colorScheme.error)
}

/** Holds the place of a screen while its routes are read. */
@Composable
internal fun ColumnScope.Loading() {
    Text(stringResource(R.string.loading_route), modifier = Modifier.weight(1f).padding(horizontal = 20.dp))
}
