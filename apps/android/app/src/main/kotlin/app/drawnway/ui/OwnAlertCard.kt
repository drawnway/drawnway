package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.drawnway.R
import app.drawnway.core.HazardKind
import app.drawnway.core.OwnAlertAhead
import app.drawnway.core.OwnAlertKind
import app.drawnway.mapIcon

/** A mark of the driver's own coming up, in the shape of the other road notices. */
@Composable
internal fun OwnAlertCard(ahead: OwnAlertAhead) {
    val distance = rememberDistanceText(ahead.distanceM)
    val (title, icon) =
        when (ahead.kind) {
            OwnAlertKind.HOLE -> R.string.own_alert_hole_ahead to R.drawable.ic_map_own
            OwnAlertKind.BUMP -> R.string.bump_ahead to HazardKind.SPEED_BUMP.mapIcon
            OwnAlertKind.CAMERA -> R.string.camera_ahead to R.drawable.ic_map_camera
        }
    val name = stringResource(title)
    NoticeCard(icon, "$name, $distance", announced = rememberSpokenAlert(name, ahead.distanceM)) { DistanceAndName(distance, name) }
}
