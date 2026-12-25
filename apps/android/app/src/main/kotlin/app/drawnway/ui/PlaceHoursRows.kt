package app.drawnway.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.drawnway.R
import app.drawnway.closedOnArrival
import app.drawnway.core.OpenState
import app.drawnway.openingIn

private const val SECONDS_PER_MINUTE = 60.0

/** Further off than this, a time of day alone would be read as today's. */
private const val DAY_MIN = 1_440

/** Whether the place is open now, and until when. Nothing where that is not known. */
@Composable
internal fun OpenNowRow(hours: String?) {
    if (hours == null) return
    val now = openingIn(hours, seconds = 0.0)
    val change = now.changesInMin?.toInt()?.takeIf { it < DAY_MIN }
    val time = rememberArrivalText((change ?: 0) * SECONDS_PER_MINUTE)
    val text =
        when (now.state) {
            OpenState.OPEN -> if (change == null) stringResource(R.string.hours_open) else stringResource(R.string.hours_open_until, time)
            OpenState.CLOSED -> if (change == null) stringResource(R.string.hours_closed) else stringResource(R.string.hours_opens_at, time)
            OpenState.UNKNOWN -> return
        }
    Text(text, style = MaterialTheme.typography.bodyLarge)
}

/** Closed on arrival, or whether it is open now for a route kept without the time it takes. */
@Composable
internal fun HoursAtTheEnd(
    hours: String?,
    driveSeconds: Double?,
) {
    if (driveSeconds != null) ClosedOnArrival(hours, driveSeconds) else OpenNowRow(hours)
}

/** Told before the driver sets off: the place is closed by the time they get there. */
@Composable
internal fun ClosedOnArrival(
    hours: String?,
    driveSeconds: Double,
) {
    if (closedOnArrival(hours, driveSeconds)) {
        Said(stringResource(R.string.hours_closed_on_arrival, rememberArrivalText(driveSeconds)), failed = true)
    }
}
