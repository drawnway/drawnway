package app.drawnway

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import app.drawnway.core.CameraKind
import app.drawnway.core.DriveState
import app.drawnway.core.HazardKind
import app.drawnway.core.OwnAlertKind
import app.drawnway.core.ShownDistance
import app.drawnway.core.Sign
import app.drawnway.ui.arrivalMinute
import app.drawnway.ui.shownDistance
import app.drawnway.ui.signLabel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformWhile
import java.time.ZoneId

/**
 * Everything the notification displays, already rounded: two that are equal look the same, so
 * it is drawn again only when one changes. No route names, coordinates or street addresses.
 */
internal data class GuidanceNotice(
    @StringRes val title: Int,
    @DrawableRes val icon: Int = R.drawable.ic_navigation,
    /** To the next turn or, off the route, back to it. Written with the title. */
    val distance: ShownDistance? = null,
    /** What is left of the trip. */
    val left: ShownDistance? = null,
    /** The minute of the day the trip ends, counted from 1970. */
    val arrival: Long? = null,
    /** The clock that minute is read on. Over a zone border the time shown changes and the minute does not. */
    val arrivalZone: ZoneId? = arrival?.let { ZoneId.systemDefault() },
    val camera: CameraNotice? = null,
    /** A bump, crossing or rough stretch coming up, when it is the alert to tell first. */
    val hazard: HazardNotice? = null,
    val own: OwnAlertNotice? = null,
    /** A toll coming up. */
    val toll: TollNotice? = null,
    /** A fixed line under the title, for a state that has no distances to show. */
    @StringRes val note: Int? = null,
    /** How much of the route is behind, out of [PROGRESS_STEPS]. Null when the trip has no length to measure by. */
    val progress: Int? = null,
    val paused: Boolean = false,
    val muted: Boolean = false,
    /** Whether the driver lets the trip be used over the lock screen. */
    val overLock: Boolean = true,
    /** The driver asked for colors told apart with color blindness. */
    val clearColors: Boolean = false,
)

/** A camera coming up. No distance where the law lets only a stretch be named. */
internal data class CameraNotice(
    val distance: ShownDistance?,
    val redLight: Boolean = false,
    /** Near the route, not on it. */
    val near: Boolean = false,
)

internal data class OwnAlertNotice(
    val kind: OwnAlertKind,
    val distance: ShownDistance,
)

internal data class HazardNotice(
    val kind: HazardKind,
    val distance: ShownDistance,
)

internal data class TollNotice(
    val distance: ShownDistance,
    val tag: TollTag,
)

/** What the notification says of the road ahead: a text, and the distance written into it if any. */
internal data class AlertLine(
    @StringRes val text: Int,
    val distance: ShownDistance?,
    /** What a toll line adds under it. */
    val toll: TollTag? = null,
)

internal fun alertLine(notice: GuidanceNotice): AlertLine? {
    val camera = notice.camera
    val hazard = notice.hazard
    return when {
        // One of the two at most, and only when it is what comes first on the road.
        hazard != null -> AlertLine(hazard.kind.noticeLine, hazard.distance)

        notice.own != null -> AlertLine(notice.own.kind.noticeLine, notice.own.distance)

        camera?.distance != null -> AlertLine(cameraLine(camera), camera.distance)

        // Inside a zone there is nothing ahead to tell the distance of, and a toll has one.
        notice.toll != null -> AlertLine(R.string.notice_toll, notice.toll.distance, notice.toll.tag)

        camera != null -> AlertLine(R.string.camera_zone, null)

        else -> null
    }
}

private fun cameraLine(camera: CameraNotice): Int =
    when {
        camera.near -> R.string.notice_camera_near
        camera.redLight -> R.string.notice_red_light
        else -> R.string.notice_camera
    }

/** The bar of the notification moves in this many steps, so it is not drawn again at every position. */
internal const val PROGRESS_STEPS = 20

/**
 * How much of a route of [lengthM] is behind with [remainingM] to go, in steps of the bar. A
 * trip straight to a place has no length: what is left of it grows when the driver turns away.
 */
internal fun tripProgress(
    lengthM: Double?,
    remainingM: Double,
): Int? {
    // A length of zero, or one that is no number, gives a share that is no number either.
    val behind = lengthM?.let { 1.0 - remainingM / it }?.takeIf { lengthM > 0.0 && it.isFinite() } ?: return null
    return (behind.coerceIn(0.0, 1.0) * PROGRESS_STEPS).toInt()
}

/** Rounds a distance for display. A parameter, so the JVM tests need no native library. */
internal typealias Rounder = (meters: Double, preferences: Preferences) -> ShownDistance

internal fun shownFor(
    meters: Double,
    preferences: Preferences,
): ShownDistance = shownDistance(meters, preferences.unitsInUse)

internal fun notificationLocaleTags(
    state: Flow<UiState>,
    deviceLocales: Flow<String>,
): Flow<String> = combine(state, deviceLocales) { ui, device -> ui.preferences.language?.tag ?: device }.distinctUntilChanged()

/** The notification before the first position. */
internal fun waitingNotice(preferences: Preferences): GuidanceNotice =
    GuidanceNotice(
        R.string.waiting_for_gps,
        note = R.string.notice_waiting,
        muted = preferences.muted,
        overLock = preferences.overLockScreen,
    )

internal fun guidanceNotice(
    state: UiState,
    drive: DriveState?,
    round: Rounder = ::shownFor,
    nowMillis: Long = System.currentTimeMillis(),
): GuidanceNotice? {
    val notice =
        when {
            state.phase == Phase.Arrived -> {
                GuidanceNotice(R.string.arrived, R.drawable.ic_sign_arrive, note = R.string.notice_arrived)
            }

            state.phase != Phase.Driving -> {
                return null
            }

            state.paused -> {
                GuidanceNotice(R.string.paused, R.drawable.ic_pause, note = R.string.notice_paused, paused = true)
            }

            // The last position is old, so the turn and the distance it gives are too.
            state.signalLost -> {
                val note = if (state.signalWeak) R.string.signal_weak_note else R.string.signal_lost
                GuidanceNotice(state.signalTitle() ?: R.string.signal_lost_title, note = note)
            }

            drive == null -> {
                waitingNotice(state.preferences)
            }

            drive.pointsBack -> {
                GuidanceNotice(
                    R.string.off_route,
                    R.drawable.ic_warning,
                    distance = drive.offRouteByM?.let { round(it, state.preferences) },
                    note = if (state.toCharger) R.string.ev_way_yet else R.string.notice_off_route,
                )
            }

            else -> {
                onRouteNotice(state, drive, round, nowMillis)
            }
        }
    return notice.copy(muted = state.preferences.muted, overLock = state.preferences.overLockScreen)
}

private fun onRouteNotice(
    state: UiState,
    drive: DriveState,
    round: Rounder,
    nowMillis: Long,
): GuidanceNotice {
    val preferences = state.preferences
    val turn = drive.next
    val ahead = roadAhead(drive.camera, drive.hazard, drive.own)
    return GuidanceNotice(
        title = turn?.let { signLabel(it.sign) } ?: R.string.navigation_active,
        icon = turn?.let { signDrawable(it.sign) } ?: R.drawable.ic_navigation,
        distance = turn?.let { round(it.distanceM, preferences) },
        // With no route nothing is left to drive.
        left = round(drive.remainingM, preferences).takeUnless { state.freeDrive },
        arrival = drive.timeLeftS?.let { arrivalMinute(nowMillis, it) },
        camera =
            drive.camera?.let { camera ->
                CameraNotice(camera.distanceM?.let { round(it, preferences) }, camera.kind == CameraKind.RED_LIGHT, camera.near)
            },
        hazard = (ahead as? RoadAhead.Hazard)?.ahead?.let { HazardNotice(it.kind, round(it.distanceM, preferences)) },
        own = (ahead as? RoadAhead.Own)?.ahead?.let { OwnAlertNotice(it.kind, round(it.distanceM, preferences)) },
        toll = drive.toll?.let { TollNotice(round(it.distanceM, preferences), it.tag) },
        progress = tripProgress(state.route?.lengthMeters?.takeIf { state.route.toPlace == null }, drive.remainingM),
        clearColors = preferences.clearColors,
    )
}

/** The sign as a picture the system can draw: the shapes of the banner on the screen. */
@DrawableRes
internal fun signDrawable(sign: Sign): Int =
    when (sign) {
        Sign.DEPART, Sign.STRAIGHT, Sign.KEEP_MIDDLE, Sign.MERGE -> R.drawable.ic_sign_straight
        Sign.U_TURN -> R.drawable.ic_sign_u_turn
        Sign.SHARP_LEFT -> R.drawable.ic_sign_sharp_left
        Sign.LEFT -> R.drawable.ic_sign_left
        Sign.SLIGHT_LEFT, Sign.KEEP_LEFT -> R.drawable.ic_sign_slight_left
        Sign.SLIGHT_RIGHT, Sign.KEEP_RIGHT, Sign.RAMP, Sign.EXIT -> R.drawable.ic_sign_slight_right
        Sign.RIGHT -> R.drawable.ic_sign_right
        Sign.SHARP_RIGHT -> R.drawable.ic_sign_sharp_right
        Sign.ROUNDABOUT -> R.drawable.ic_sign_roundabout
        Sign.ARRIVE, Sign.STOP -> R.drawable.ic_sign_arrive
    }

/**
 * A single trip. It ends when the trip does: after the arrival notice, or with no notice when
 * the driver stops. Completion releases foreground status in both cases.
 */
internal fun guidanceNotices(
    state: Flow<UiState>,
    drive: Flow<DriveState?>,
    round: Rounder = ::shownFor,
    now: () -> Long = System::currentTimeMillis,
): Flow<GuidanceNotice> =
    combine(state, drive) { ui, current -> ui.phase to guidanceNotice(ui, current, round, now()) }
        .transformWhile { (phase, notice) ->
            notice?.let { emit(it) }
            phase == Phase.Driving
        }.distinctUntilChanged()
