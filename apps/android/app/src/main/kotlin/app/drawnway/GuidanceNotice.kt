package app.drawnway

import androidx.annotation.StringRes
import app.drawnway.core.DriveState
import app.drawnway.ui.roundDistance
import app.drawnway.ui.signLabel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.takeWhile

/** Only what the notification displays. No route names, coordinates or street addresses. */
internal data class GuidanceNotice(
    @StringRes val title: Int,
    val meters: Int? = null,
)

internal fun notificationLocaleTags(
    state: Flow<UiState>,
    deviceLocales: Flow<String>,
): Flow<String> = combine(state, deviceLocales) { ui, device -> ui.preferences.language?.tag ?: device }.distinctUntilChanged()

internal fun guidanceNotice(
    state: UiState,
    fix: DriveState?,
): GuidanceNotice? {
    val turn = fix?.next
    return when {
        state.phase != Phase.Driving -> null
        fix == null -> GuidanceNotice(R.string.waiting_for_gps)
        fix.offRoute -> GuidanceNotice(R.string.off_route)
        turn == null -> GuidanceNotice(R.string.navigation_active, roundDistance(fix.remainingM))
        else -> GuidanceNotice(signLabel(turn.sign), roundDistance(turn.distanceM))
    }
}

/** A single trip. Completion releases foreground status on both stop and arrival. */
internal fun guidanceNotices(
    state: Flow<UiState>,
    drive: Flow<DriveState?>,
): Flow<GuidanceNotice> =
    combine(state, drive, ::guidanceNotice)
        .takeWhile { it != null }
        .filterNotNull()
        .distinctUntilChanged()
