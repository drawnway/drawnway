package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.LegWays
import app.drawnway.R
import app.drawnway.lengthMeters

/** The ways to drive one leg, told apart by length and time. The one picked is on the map at once. */
@Composable
internal fun LegWayRows(
    offered: LegWays,
    onRetry: () -> Unit,
    onPick: (Int) -> Unit,
) {
    val ways = offered.ways
    if (ways.isNullOrEmpty()) {
        Text(
            stringResource(
                when {
                    ways == null -> R.string.draw_ways_finding
                    offered.failed -> R.string.error_road_service
                    else -> R.string.draw_ways_none
                },
            ),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (offered.failed) {
            TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.nearby_retry)) }
        }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth().selectableGroup()) {
        ways.forEachIndexed { index, way ->
            val meters = remember(way) { lengthMeters(way.line) }
            val about = listOfNotNull(rememberDistanceText(meters), way.seconds?.let { rememberElapsedText(it) })
            Choice(stringResource(R.string.draw_way, index + 1, about.joinToString(" · ")), offered.chosen == index) { onPick(index) }
        }
    }
}
