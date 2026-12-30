package app.drawnway

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.drawnway.core.CameraAhead
import app.drawnway.core.FirstAhead
import app.drawnway.core.HazardAhead
import app.drawnway.core.HazardKind
import app.drawnway.core.OwnAlertAhead
import app.drawnway.core.OwnAlertKind
import app.drawnway.core.firstAhead

/** The one thing on the road ahead to warn of, wherever the trip is shown. */
internal sealed interface RoadAhead {
    data class Hazard(
        val ahead: HazardAhead,
    ) : RoadAhead

    data class Own(
        val ahead: OwnAlertAhead,
    ) : RoadAhead

    data class Camera(
        val ahead: CameraAhead,
    ) : RoadAhead
}

/** What to warn of first, as the core tells. */
internal fun roadAhead(
    camera: CameraAhead?,
    hazard: HazardAhead?,
    own: OwnAlertAhead?,
): RoadAhead? =
    when (firstAhead(camera, hazard, own)) {
        FirstAhead.CAMERA -> camera?.let(RoadAhead::Camera)
        FirstAhead.HAZARD -> hazard?.let(RoadAhead::Hazard)
        FirstAhead.OWN -> own?.let(RoadAhead::Own)
        null -> null
    }

/** The line of the notification for a mark of the driver's own, with the distance in it. */
@get:StringRes
internal val OwnAlertKind.noticeLine: Int
    get() =
        when (this) {
            OwnAlertKind.HOLE -> R.string.notice_own_hole
            OwnAlertKind.BUMP -> R.string.notice_bump
            OwnAlertKind.CAMERA -> R.string.notice_camera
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
            HazardKind.FLOOD -> R.string.flood_ahead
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
            HazardKind.FLOOD -> R.string.notice_flood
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
            HazardKind.FLOOD -> R.drawable.ic_map_flood
        }
