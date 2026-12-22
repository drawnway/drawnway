package app.drawnway

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.drawnway.core.CameraAhead
import app.drawnway.core.HazardAhead
import app.drawnway.core.HazardKind

/** One warning at a time: a camera wins over a bump or a crossing, since it carries a legal speed. */
internal fun hazardShown(
    camera: CameraAhead?,
    hazard: HazardAhead?,
): HazardAhead? = hazard.takeIf { camera == null }

@get:StringRes
internal val HazardKind.aheadName: Int
    get() =
        when (this) {
            HazardKind.SPEED_BUMP -> R.string.bump_ahead
            HazardKind.LEVEL_CROSSING -> R.string.crossing_ahead
        }

/** The line of the notification, with the distance in it. */
@get:StringRes
internal val HazardKind.noticeLine: Int
    get() =
        when (this) {
            HazardKind.SPEED_BUMP -> R.string.notice_bump
            HazardKind.LEVEL_CROSSING -> R.string.notice_crossing
        }

/** The mark of the map, used on the card too. */
@get:DrawableRes
internal val HazardKind.mapIcon: Int
    get() =
        when (this) {
            HazardKind.SPEED_BUMP -> R.drawable.ic_map_bump
            HazardKind.LEVEL_CROSSING -> R.drawable.ic_map_crossing
        }
