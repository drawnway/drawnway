package app.drawnway.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.core.Point
import app.drawnway.core.Walk
import app.drawnway.core.walkTo
import app.drawnway.nav.herePoint
import app.drawnway.nav.lastKnownPoint
import app.drawnway.planNow

/** What is left on foot after the arrival, when the place asked for is off the road. */
internal fun UiState.lastWalk(): Walk? {
    val stopped = totals?.arrivedAt ?: return null
    val place = plan.hunt?.place?.point ?: route?.toPlace ?: planNow()?.destination?.point ?: return null
    return walkTo(stopped, place)
}

/** How far, how long and which way on foot from where the phone is to [to]. */
@Composable
internal fun WalkFromHere(to: Point) {
    val context = LocalContext.current
    val here by produceState(context.lastKnownPoint(), to) { herePoint(context, approximate = true)?.let { value = it } }
    val walk = remember(here, to) { here?.let { walkTo(it, to) } } ?: return
    WalkText(R.string.walk_to_car, walk)
}

@Composable
internal fun WalkText(
    label: Int,
    walk: Walk,
) {
    val way = stringArrayResource(R.array.walk_ways).getOrNull(walk.eighth.toInt()) ?: return
    Text(
        stringResource(label, rememberDistanceText(walk.distanceM), way, rememberDurationText(walk.seconds)),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
