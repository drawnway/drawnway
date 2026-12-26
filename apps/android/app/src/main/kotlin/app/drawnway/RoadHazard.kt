package app.drawnway

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.drawnway.core.CameraAhead
import app.drawnway.core.HazardAhead
import app.drawnway.core.HazardKind
import app.drawnway.core.OwnAlertAhead

/** The mark of the driver's own to show: a camera hides it only while the camera is the nearer one. */
internal fun ownAlertShown(
    camera: CameraAhead?,
    own: OwnAlertAhead?,
): OwnAlertAhead? = own?.takeIf { it.distanceM < (camera?.distanceM ?: Double.POSITIVE_INFINITY) }

/**
 * What comes first on the road is shown first: a camera on the route hides only what is not nearer than it.
 * A stretch where speed is checked has no distance and may last long: it hides nothing.
 */
internal fun hazardShown(
    camera: CameraAhead?,
    hazard: HazardAhead?,
): HazardAhead? {
    val cameraM = camera?.takeUnless { it.near }?.distanceM ?: Double.POSITIVE_INFINITY
    return hazard?.takeIf { it.distanceM < cameraM }
}

@get:StringRes
internal val HazardKind.aheadName: Int
    get() =
        when (this) {
            HazardKind.SPEED_BUMP -> R.string.bump_ahead
            HazardKind.LEVEL_CROSSING -> R.string.crossing_ahead
            HazardKind.UNPAVED -> R.string.unpaved_ahead
            HazardKind.ROUGH_PAVING -> R.string.rough_paving_ahead
            HazardKind.CLOSED_ROAD -> R.string.road_closed_ahead
        }

/** The line of the notification, with the distance in it. */
@get:StringRes
internal val HazardKind.noticeLine: Int
    get() =
        when (this) {
            HazardKind.SPEED_BUMP -> R.string.notice_bump
            HazardKind.LEVEL_CROSSING -> R.string.notice_crossing
            HazardKind.UNPAVED -> R.string.notice_unpaved
            HazardKind.ROUGH_PAVING -> R.string.notice_rough_paving
            HazardKind.CLOSED_ROAD -> R.string.notice_closed
        }

/** The sign of the card. Bumps and crossings are marked on the map with it too. */
@get:DrawableRes
internal val HazardKind.mapIcon: Int
    get() =
        when (this) {
            HazardKind.SPEED_BUMP -> R.drawable.ic_map_bump
            HazardKind.LEVEL_CROSSING -> R.drawable.ic_map_crossing
            HazardKind.UNPAVED -> R.drawable.ic_map_unpaved
            HazardKind.ROUGH_PAVING -> R.drawable.ic_map_setts
            HazardKind.CLOSED_ROAD -> R.drawable.ic_map_closed
        }
