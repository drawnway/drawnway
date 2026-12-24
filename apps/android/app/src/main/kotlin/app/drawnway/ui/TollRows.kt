package app.drawnway.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.R
import app.drawnway.core.Point
import app.drawnway.core.Tolls
import app.drawnway.moneyText
import java.util.Locale

/** What became of the question of what the route costs. */
private sealed interface Toll {
    data object NotAsked : Toll

    data object Asking : Toll

    class Known(
        val tolls: Tolls?,
    ) : Toll
}

/** The tolls and motorway passes of the route, asked for only at a tap: the line goes to the map service for it. */
@Composable
internal fun TollRows(
    line: List<Point>,
    ask: suspend (List<Point>) -> Tolls?,
) {
    var toll by remember(line) { mutableStateOf<Toll>(Toll.NotAsked) }
    LaunchedEffect(line, toll == Toll.Asking) {
        if (toll == Toll.Asking) toll = Toll.Known(ask(line))
    }
    when (val now = toll) {
        Toll.NotAsked -> TollButton { toll = Toll.Asking }
        Toll.Asking -> Text(stringResource(R.string.tolls_asking))
        is Toll.Known -> now.tolls?.let { TollSummary(it) } ?: TollFailed { toll = Toll.Asking }
    }
}

@Composable
private fun TollButton(onClick: () -> Unit) {
    OutlinedButton(onClick, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.tolls_ask)) }
}

@Composable
private fun TollFailed(onAgain: () -> Unit) {
    Column {
        Text(stringResource(R.string.nearby_failed), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        TollButton(onAgain)
    }
}

@Composable
private fun TollSummary(tolls: Tolls) {
    val locale = LocalResources.current.configuration.locales[0]
    val points = tolls.points.toInt()
    val priced = tolls.priced.toInt()
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        Text(if (points == 0) stringResource(R.string.tolls_none) else pluralStringResource(R.plurals.tolls_points, points, points))
        if (priced > 0) {
            val sum = tolls.sums.joinToString(" + ") { moneyText(it.amount, it.currency, locale) }
            Text(stringResource(R.string.tolls_sum, sum), style = MaterialTheme.typography.titleMedium)
            rememberMonthText(tolls.asOf)?.let {
                Text(stringResource(R.string.tolls_as_of, it), style = MaterialTheme.typography.bodySmall)
            }
        }
        if (priced < points) Text(pluralStringResource(R.plurals.tolls_unpriced, points - priced, points - priced))
        if (tolls.passes.isNotEmpty()) {
            val countries =
                tolls.passes.joinToString {
                    Locale
                        .Builder()
                        .setRegion(it)
                        .build()
                        .getDisplayCountry(locale)
                }
            Text(stringResource(R.string.tolls_passes, countries))
        }
        Text(
            stringResource(R.string.tolls_source),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
