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
import app.drawnway.doorsAtTheEnd
import app.drawnway.nav.herePoint
import app.drawnway.nav.lastKnownPoint
import app.drawnway.planNow

/** What is left on foot after the arrival, when the place asked for is off the road. */
internal class LastWalk(
    /** To a door of the place, and not only to where the place is. */
    val toTheDoor: Boolean,
    val walk: Walk,
)

internal fun UiState.lastWalk(): LastWalk? {
    val stopped = totals?.arrivedAt ?: return null
    // The nearest door, unless the destination was swapped for somewhere to park.
    val doors = if (plan.hunt == null) doorsAtTheEnd() else emptyList()
    val toADoor = doors.mapNotNull { walkTo(stopped, it) }.minByOrNull { it.distanceM }
    val place = plan.hunt?.place?.point ?: route?.toPlace ?: planNow()?.destination?.point
    val walk = toADoor ?: place?.let { walkTo(stopped, it) }
    return walk?.let { LastWalk(toTheDoor = toADoor != null, it) }
}

@Composable
internal fun LastWalkText(last: LastWalk) = WalkText(if (last.toTheDoor) R.string.walk_to_door else R.string.walk_to_place, last.walk)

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
