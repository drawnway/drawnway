package app.drawnway.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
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
import app.drawnway.Preferences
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

/** The money of a trip, and how the driver sets it right. */
@Immutable
internal class MoneyActions(
    val preferences: Preferences,
    val change: ((Preferences) -> Preferences) -> Unit,
)

/**
 * The tolls of the route: those [known] from what is read of every route, or asked for at a tap,
 * for the line goes to the map service for it. The motorway passes are told only by the latter.
 */
@Composable
internal fun TollRows(
    line: List<Point>,
    known: Tolls?,
    ask: suspend (List<Point>) -> Tolls?,
    money: MoneyActions,
) {
    // A price set right makes an answer from before it wrong.
    var toll by remember(line) { mutableStateOf<Toll>(Toll.NotAsked) }
    var askedWith by remember(line) { mutableStateOf(money.preferences.ownTolls) }
    LaunchedEffect(line, money.preferences.ownTolls) {
        if (askedWith != money.preferences.ownTolls && toll != Toll.NotAsked) toll = Toll.Asking
        askedWith = money.preferences.ownTolls
    }
    LaunchedEffect(line, toll == Toll.Asking) {
        if (toll == Toll.Asking) toll = Toll.Known(ask(line))
    }
    val now = toll
    val told = (now as? Toll.Known)?.tolls ?: known
    if (told != null) TollSummary(told, money)
    when (now) {
        Toll.NotAsked -> TollButton(if (known == null) R.string.tolls_ask else R.string.tolls_ask_passes) { toll = Toll.Asking }
        Toll.Asking -> Text(stringResource(R.string.tolls_asking))
        is Toll.Known -> if (now.tolls == null) TollFailed { toll = Toll.Asking }
    }
}

@Composable
private fun TollButton(
    label: Int,
    onClick: () -> Unit,
) {
    OutlinedButton(onClick, Modifier.heightIn(min = 48.dp)) { Text(stringResource(label)) }
}

@Composable
private fun TollFailed(onAgain: () -> Unit) {
    Column {
        Text(stringResource(R.string.nearby_failed), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        TollButton(R.string.tolls_ask, onAgain)
    }
}

@Composable
private fun TollSummary(
    tolls: Tolls,
    money: MoneyActions,
) {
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
    for (toll in tolls.plazas) TollRow(toll, money)
}
