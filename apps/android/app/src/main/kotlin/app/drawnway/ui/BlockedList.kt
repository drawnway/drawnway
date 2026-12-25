package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.BlockedWay
import app.drawnway.R
import app.drawnway.RoadPlan
import app.drawnway.savedBy

/** Under the routes offered, the ways through what the driver avoids: how long each takes, and the way to let it through. */
@Composable
internal fun BlockedList(
    plan: RoadPlan,
    busy: Boolean,
    onUnblock: (Int) -> Unit,
) {
    if (plan.blocked.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.blocked_ways), style = MaterialTheme.typography.titleSmall)
        plan.blocked.forEachIndexed { index, way -> BlockedRow(way, plan.savedBy(way), busy) { onUnblock(index) } }
    }
}

@Composable
private fun BlockedRow(
    way: BlockedWay,
    savedS: Double?,
    busy: Boolean,
    onUnblock: () -> Unit,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val distance = rememberDistanceText(way.choice.lengthM)
    val duration = rememberDurationText(way.choice.timeS)
    val timed = way.choice.timeS > 0.0
    val saved = rememberDurationText(savedS ?: 0.0)
    val names =
        way.entered
            .map { enteredName(it) }
            .distinct()
            .joinToString(", ")
    val lift = stringResource(R.string.avoided_lift)
    val spoken = stringResource(R.string.avoided_action_label, lift, names)
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
        contentColor = muted,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_lock), contentDescription = null, modifier = Modifier.padding(end = 8.dp).size(20.dp))
                Text(
                    if (timed) duration else distance,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(end = 12.dp),
                )
                if (savedS != null) Text(stringResource(R.string.blocked_ways_saves, saved), style = MaterialTheme.typography.titleMedium)
            }
            Text(stringResource(R.string.blocked_ways_through, names), style = MaterialTheme.typography.bodyMedium)
            val rest = listOfNotNull(distance.takeIf { timed }, way.choice.via).joinToString(" · ")
            if (rest.isNotEmpty()) Text(rest, style = MaterialTheme.typography.bodySmall)
            OutlinedButton(
                onClick = onUnblock,
                enabled = !busy,
                modifier = Modifier.padding(top = 4.dp).heightIn(min = 48.dp).semantics { contentDescription = spoken },
            ) { Text(lift) }
        }
    }
}
