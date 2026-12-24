package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.drawnway.R
import app.drawnway.core.DriveState
import app.drawnway.core.RoadLimit
import app.drawnway.core.SignStyle

/** The speed and the limit of the road, read as one pair. */
@Composable
internal fun SpeedGauges(
    current: DriveState?,
    speedometer: Boolean,
    trip: TripView,
    onlyAbove: Boolean = false,
) {
    val gauge = current?.takeIf { speedometer }
    // With no signal or paused, the place held is an old one, and so is its limit.
    val limit = current?.roadLimit?.takeUnless { trip.signalLost || trip.paused || (onlyAbove && current.speedKph <= it.kph.toDouble()) }
    // Nothing is laid out with nothing to show, so the panel keeps no gap for it.
    if (gauge == null && limit == null) return
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        gauge?.let { SpeedReadout(speedKnown(it, trip.signalLost || trip.paused), it.speeding, trip.signalTitle) }
        limit?.let { RoadLimitSign(it, current?.signStyle) }
    }
}

/**
 * The limit of the road the vehicle is on. An estimate is told apart by a "~" and a dashed
 * ring, and says so to a screen reader.
 */
@Composable
private fun RoadLimitSign(
    limit: RoadLimit,
    road: SignStyle?,
) {
    val units = LocalUnits.current
    val number = shownSpeed(limit.kph.toDouble(), units)
    val spoken = if (limit.estimated) R.string.road_limit_estimated_spoken else R.string.road_limit_spoken
    LimitSign(
        number = if (limit.estimated) "~$number" else number.toString(),
        estimated = limit.estimated,
        spoken = stringResource(spoken, "$number ${speedUnit(units)}"),
        road = road,
    )
}
