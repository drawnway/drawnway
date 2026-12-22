package app.drawnway

import androidx.annotation.StringRes
import app.drawnway.core.DriveState
import app.drawnway.core.ShownDistance
import app.drawnway.ui.shownDistance
import app.drawnway.ui.signLabel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformWhile

/** Only what the notification displays. No route names, coordinates or street addresses. */
internal data class GuidanceNotice(
    @StringRes val title: Int,
    val distance: ShownDistance? = null,
    /** What is left of the trip, shown beside a turn: the distance above is then the turn's. */
    val left: ShownDistance? = null,
)

/** Rounds a distance for display. A parameter, so the JVM tests need no native library. */
internal typealias Rounder = (meters: Double, preferences: Preferences) -> ShownDistance

private fun shownFor(
    meters: Double,
    preferences: Preferences,
): ShownDistance = shownDistance(meters, preferences.unitsIn(deviceCountry()))

internal fun notificationLocaleTags(
    state: Flow<UiState>,
    deviceLocales: Flow<String>,
): Flow<String> = combine(state, deviceLocales) { ui, device -> ui.preferences.language?.tag ?: device }.distinctUntilChanged()

internal fun guidanceNotice(
    state: UiState,
    fix: DriveState?,
    round: Rounder = ::shownFor,
): GuidanceNotice? {
    val turn = fix?.next
    val units = state.preferences
    return when {
        state.phase == Phase.Arrived -> GuidanceNotice(R.string.arrived)

        state.phase != Phase.Driving -> null

        state.paused -> GuidanceNotice(R.string.paused)

        // The last position is old, so the turn and the distance it gives are too.
        state.signalLost -> GuidanceNotice(R.string.signal_lost_title)

        fix == null -> GuidanceNotice(R.string.waiting_for_gps)

        fix.offRoute -> GuidanceNotice(R.string.off_route)

        turn == null -> GuidanceNotice(R.string.navigation_active, round(fix.remainingM, units))

        else -> GuidanceNotice(signLabel(turn.sign), round(turn.distanceM, units), round(fix.remainingM, units))
    }
}

/**
 * A single trip. It ends when the trip does: after the arrival notice, or with no notice when
 * the driver stops. Completion releases foreground status in both cases.
 */
internal fun guidanceNotices(
    state: Flow<UiState>,
    drive: Flow<DriveState?>,
    round: Rounder = ::shownFor,
): Flow<GuidanceNotice> =
    combine(state, drive) { ui, fix -> ui.phase to guidanceNotice(ui, fix, round) }
        .transformWhile { (phase, notice) ->
            notice?.let { emit(it) }
            phase == Phase.Driving
        }.distinctUntilChanged()
