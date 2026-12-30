package app.drawnway

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.drawnway.core.CameraAhead
import app.drawnway.core.CameraKind
import app.drawnway.core.DriveState
import app.drawnway.core.HazardKind
import app.drawnway.core.OwnAlertKind
import app.drawnway.core.ShownDistance
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/** A distance this much farther than the last one is the next warning of the same kind, not the one shown. */
private const val ANOTHER_M = 60.0

/** What a road alert outside the app can be about. */
internal enum class RoadAlertKind(
    @StringRes val line: Int,
    @DrawableRes val icon: Int,
) {
    Camera(R.string.notice_camera, R.drawable.ic_map_camera),
    RedLight(R.string.notice_red_light, R.drawable.ic_map_red_light),
    NearbyCamera(R.string.notice_camera_near, R.drawable.ic_map_camera),
    Bump(R.string.notice_bump, HazardKind.SPEED_BUMP.mapIcon),
    Crossing(R.string.notice_crossing, HazardKind.LEVEL_CROSSING.mapIcon),
    Unpaved(R.string.notice_unpaved, HazardKind.UNPAVED.mapIcon),
    RoughPaving(R.string.notice_rough_paving, HazardKind.ROUGH_PAVING.mapIcon),
    Closed(R.string.notice_closed, HazardKind.CLOSED_ROAD.mapIcon),
    Flood(R.string.notice_flood, HazardKind.FLOOD.mapIcon),
    Hole(R.string.notice_own_hole, R.drawable.ic_map_own),
    Toll(R.string.notice_toll, R.drawable.ic_map_toll),
}

/** The one road alert to show outside the app: what, and how far as written and as measured. */
internal data class RoadHeadsUp(
    val kind: RoadAlertKind,
    val meters: Double,
    val distance: ShownDistance,
    /** The price and its date, for a toll. */
    val toll: TollTag? = null,
    /** Which mark of the driver, as two holes may be close together. */
    val mark: ULong? = null,
) {
    fun isAbout(other: RoadHeadsUp): Boolean = kind == other.kind && mark == other.mark
}

internal enum class HeadsUpStep { Show, Update, Cancel, Keep }

/**
 * The alert that belongs outside the app now, or null. Only one with a distance counts: a stretch
 * where speed is checked names none and may last long.
 */
internal fun roadHeadsUp(
    state: UiState,
    drive: DriveState?,
    onScreen: Boolean,
    round: Rounder,
): RoadHeadsUp? {
    val wanted = !onScreen && state.preferences.roadAlertPopups && state.phase == Phase.Driving
    val followed = wanted && !state.paused && !state.signalLost
    if (!followed || drive == null) return null
    return roadAlert(drive)?.let { (kind, meters) ->
        val toll = drive.toll?.tag.takeIf { kind == RoadAlertKind.Toll }
        val mark = (roadAhead(drive.camera, drive.hazard, drive.own) as? RoadAhead.Own)?.ahead?.id
        RoadHeadsUp(kind, meters, round(meters, state.preferences), toll, mark)
    }
}

/** What to warn of on the road ahead, and how many meters away. Null when nothing has a distance. */
private fun roadAlert(drive: DriveState): Pair<RoadAlertKind, Double>? {
    val onTheRoad =
        when (val ahead = roadAhead(drive.camera, drive.hazard, drive.own)) {
            is RoadAhead.Hazard -> ahead.ahead.kind.alertKind to ahead.ahead.distanceM
            is RoadAhead.Own -> ahead.ahead.kind.alertKind to ahead.ahead.distanceM
            is RoadAhead.Camera -> ahead.ahead.distanceM?.let { ahead.ahead.alertKind to it }
            null -> null
        }
    // A toll asks for money and a lane, not for slowing down: what is on the road comes first.
    return onTheRoad ?: drive.toll?.let { RoadAlertKind.Toll to it.distanceM }
}

private val OwnAlertKind.alertKind: RoadAlertKind
    get() =
        when (this) {
            OwnAlertKind.HOLE -> RoadAlertKind.Hole
            OwnAlertKind.BUMP -> RoadAlertKind.Bump
            OwnAlertKind.CAMERA -> RoadAlertKind.Camera
        }

private val CameraAhead.alertKind: RoadAlertKind
    get() =
        when {
            near -> RoadAlertKind.NearbyCamera
            kind == CameraKind.RED_LIGHT -> RoadAlertKind.RedLight
            else -> RoadAlertKind.Camera
        }

/**
 * The road alert the floating window shows in place of the turn, as no alert drops down while the
 * window is there. A turn that comes first keeps its place, and so does the way back to the route.
 */
internal fun windowAlert(drive: DriveState): Pair<RoadAlertKind, Double>? =
    roadAlert(drive)?.takeUnless { (_, meters) ->
        val turnM = drive.next?.distanceM
        drive.offRoute || (turnM != null && turnM < meters)
    }

private val HazardKind.alertKind: RoadAlertKind
    get() =
        when (this) {
            HazardKind.SPEED_BUMP -> RoadAlertKind.Bump
            HazardKind.LEVEL_CROSSING -> RoadAlertKind.Crossing
            HazardKind.UNPAVED -> RoadAlertKind.Unpaved
            HazardKind.ROUGH_PAVING -> RoadAlertKind.RoughPaving
            HazardKind.CLOSED_ROAD -> RoadAlertKind.Closed
            HazardKind.FLOOD -> RoadAlertKind.Flood
        }

/** What to do with the notification, given the alert before and the alert now. */
internal fun headsUpStep(
    last: RoadHeadsUp?,
    next: RoadHeadsUp?,
    /** The driver swiped the last one away: it stays away until there is another alert. */
    dismissed: Boolean,
): HeadsUpStep =
    when {
        next == null -> if (last == null) HeadsUpStep.Keep else HeadsUpStep.Cancel
        last == null || !next.isAbout(last) || next.meters > last.meters + ANOTHER_M -> HeadsUpStep.Show
        dismissed || next.distance == last.distance -> HeadsUpStep.Keep
        else -> HeadsUpStep.Update
    }

/** The alert to show at each change of the trip, with the language to write it in. */
internal fun roadHeadsUps(
    state: Flow<UiState>,
    drive: Flow<DriveState?>,
    onScreen: Flow<Boolean>,
    localeTags: Flow<String>,
    round: Rounder = ::shownFor,
): Flow<Pair<String, RoadHeadsUp?>> =
    combine(state, drive, onScreen, localeTags) { ui, current, shown, tags -> tags to roadHeadsUp(ui, current, shown, round) }
