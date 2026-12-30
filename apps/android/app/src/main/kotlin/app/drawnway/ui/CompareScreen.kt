package app.drawnway.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.drawnway.Better
import app.drawnway.CompareRow
import app.drawnway.LoadedRoute
import app.drawnway.Looked
import app.drawnway.Measure
import app.drawnway.Measures
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.RouteLine
import app.drawnway.RouteToolActions
import app.drawnway.SavedRoute
import app.drawnway.ToolScreen
import app.drawnway.compareRows
import app.drawnway.moneyText
import kotlinx.coroutines.launch

private const val MAP_SHARE = 0.4f

/** Two routes on one map and side by side in numbers. It changes neither. */
@Composable
internal fun ColumnScope.CompareScreen(
    screen: ToolScreen.Compare,
    preferences: Preferences,
    library: LibraryActions,
) {
    val tools = library.tools
    val routes by produceState<Pair<RouteLine, RouteLine>?>(null, screen) {
        val first = tools.line(screen.first)
        val second = tools.line(screen.second)
        value = if (first == null || second == null) null else first to second
    }
    val (first, second) = routes ?: return Loading()
    var looked by remember(screen) { mutableStateOf<Pair<Looked, Looked>?>(null) }
    TwoLinesMap(first.points, second.points, Modifier.weight(MAP_SHARE).fillMaxWidth())
    Column(
        Modifier
            .weight(1f - MAP_SHARE)
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp),
    ) {
        val unnamed = stringResource(R.string.unnamed_route)
        val names = (first.entry.title ?: unnamed) to (second.entry.title ?: unnamed)
        Legend(names.first, dashed = false)
        Legend(names.second, dashed = true)
        for (row in compareRows(measures(first, looked?.first), measures(second, looked?.second)).filter {
            it.first != null || it.second != null
        }) {
            MeasureRow(row, looked?.first, looked?.second)
        }
        val missing = looked?.toList()?.any { it.isMissing(preferences.unlitCounts) } ?: true
        if (missing) {
            LookUpButton(first to second, preferences, tools) { (one, two) -> looked = one.or(looked?.first) to two.or(looked?.second) }
        }
        Column(Modifier.padding(vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
            for ((route, name) in listOf(first to names.first, second to names.second)) {
                PrimaryButton(stringResource(R.string.compare_open, name), {
                    tools.show(null)
                    library.open(route.entry.id)
                })
            }
        }
    }
}

/** What only the services know is asked for at a tap, since it sends the lines out. */
@Composable
private fun LookUpButton(
    routes: Pair<RouteLine, RouteLine>,
    preferences: Preferences,
    tools: RouteToolActions,
    onLooked: (Pair<Looked, Looked>) -> Unit,
) {
    if (!preferences.onlineLookups) {
        Text(stringResource(R.string.compare_offline), style = MaterialTheme.typography.bodyMedium)
        return
    }
    var asking by remember(routes.first, routes.second) { mutableStateOf(false) }
    var failed by remember(routes.first, routes.second) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    if (failed) Text(stringResource(R.string.error_road_service), color = MaterialTheme.colorScheme.error)
    OutlinedButton(
        onClick = {
            asking = true
            scope.launch {
                val first = tools.lookUp(routes.first, preferences.unlitCounts)
                val second = tools.lookUp(routes.second, preferences.unlitCounts)
                failed = first.isMissing(preferences.unlitCounts) || second.isMissing(preferences.unlitCounts)
                onLooked(first to second)
                asking = false
            }
        },
        enabled = !asking,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) { Text(stringResource(if (asking) R.string.compare_looking else R.string.compare_look_up)) }
}

private fun measures(
    route: RouteLine,
    looked: Looked?,
) = Measures(
    seconds = route.entry.seconds,
    lengthMeters = route.lengthMeters,
    crossings = looked?.crossings,
    tollPoints = looked?.tolls?.points?.toInt(),
    climbMeters = looked?.climbMeters,
)

/** Says which line on the map is which route, drawn as it is there. */
@Composable
internal fun Legend(
    name: String,
    dashed: Boolean,
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
        Canvas(Modifier.padding(end = 8.dp).size(width = 40.dp, height = 12.dp)) {
            val dash = 6.dp.toPx()
            if (dashed) {
                drawLine(SecondLineBed, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 6.dp.toPx())
            }
            drawLine(
                color = if (dashed) SecondLineColor else FirstLineColor,
                start = Offset(0f, size.height / 2),
                end = Offset(size.width, size.height / 2),
                strokeWidth = (if (dashed) 3.dp else 7.dp).toPx(),
                pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(dash, dash)) else null,
            )
        }
        Text(name, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun MeasureRow(
    row: CompareRow,
    first: Looked?,
    second: Looked?,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).semantics(mergeDescendants = true) {}) {
        Text(
            stringResource(label(row.measure)),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(Modifier.fillMaxWidth()) {
            Value(row.measure, row.first, first, row.better == Better.First, Modifier.weight(1f))
            Value(row.measure, row.second, second, row.better == Better.Second, Modifier.weight(1f))
        }
    }
}

private fun label(measure: Measure): Int =
    when (measure) {
        Measure.Time -> R.string.compare_time
        Measure.Length -> R.string.compare_length
        Measure.Crossings -> R.string.compare_crossings
        Measure.Tolls -> R.string.compare_tolls
        Measure.Climb -> R.string.compare_climb
    }

@Composable
private fun Value(
    measure: Measure,
    value: Double?,
    looked: Looked?,
    better: Boolean,
    modifier: Modifier,
) {
    val text = if (value == null) stringResource(R.string.compare_unknown) else valueText(measure, value, looked)
    Column(modifier.padding(end = 8.dp)) {
        Text(text, style = MaterialTheme.typography.bodyLarge, fontWeight = if (better) FontWeight.Bold else null)
        // Said in words too: weight alone is not seen by everyone.
        if (better) Text(stringResource(R.string.compare_better), color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun valueText(
    measure: Measure,
    value: Double,
    looked: Looked?,
): String {
    val locale = LocalResources.current.configuration.locales[0]
    return when (measure) {
        Measure.Time -> {
            rememberDurationText(value)
        }

        Measure.Length -> {
            rememberDistanceText(value)
        }

        Measure.Crossings -> {
            value.toInt().toString()
        }

        Measure.Tolls -> {
            // A sum of only some of the toll points would read as the whole price.
            val whole =
                looked
                    ?.tolls
                    ?.takeIf { it.priced == it.points }
                    ?.sums
                    .orEmpty()
            listOf(value.toInt().toString())
                .plus(whole.map { moneyText(it.amount, it.currency, locale) })
                .joinToString(" · ")
        }

        Measure.Climb -> {
            heightText(value, LocalUnits.current, locale)
        }
    }
}

/** On the ready screen of a route: a saved calculated way between the same ends, to compare with. */
@Composable
internal fun CompareWithCalculated(
    route: LoadedRoute,
    saved: List<SavedRoute>,
    tools: RouteToolActions,
) {
    val id = route.id ?: return
    val twin by produceState<String?>(null, id, saved.map { it.id }) { value = tools.calculatedTwin(id, saved) }
    val other = twin ?: return
    OutlinedButton(
        onClick = { tools.show(ToolScreen.Compare(id, other)) },
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) { Text(stringResource(R.string.compare_with_calculated)) }
}
