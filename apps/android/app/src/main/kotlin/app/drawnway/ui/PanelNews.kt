package app.drawnway.ui

import android.content.res.Configuration
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.Phase
import app.drawnway.Problem
import app.drawnway.R
import app.drawnway.UiState

/** What went wrong, with the way to settle it where there is one. */
@Composable
internal fun PanelNews(
    state: UiState,
    onInstallVoice: () -> Unit,
    onParkHere: (Boolean) -> Unit,
) {
    if (state.parkHere != null && state.phase != Phase.Driving) ParkHereRow(onParkHere)
    val message = statusText(state)
    if (message != null) {
        Text(
            text = message,
            color = if (state.problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    if (state.problem == Problem.NoRoadAround) {
        TextButton(onClick = LocalRefused.current.open, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.refused_list_title))
        }
    }
    if (state.problem == null && state.voiceMissing) {
        TextButton(onClick = onInstallVoice, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.install_voice))
        }
    }
}

/** The one line under the buttons: what went wrong, or that the voice is missing. */
@Composable
private fun statusText(state: UiState): String? {
    val blocked = state.blocked
    if (state.problem == Problem.NoRoadAround && blocked != null) {
        return stringResource(R.string.error_no_road_around_named, enteredName(blocked))
    }
    val text =
        when (state.problem) {
            Problem.BadFile -> R.string.error_bad_file
            Problem.FileTooLarge -> R.string.error_file_too_large
            Problem.FileCompressed -> R.string.error_file_compressed
            Problem.FileWithoutLine -> R.string.error_file_no_line
            Problem.FileBadPoint -> R.string.error_file_bad_point
            Problem.FileTooLong -> R.string.error_file_too_long
            Problem.NoLocation -> R.string.error_no_gps_permission
            Problem.NoGps -> R.string.error_no_gps
            Problem.LocationOff -> R.string.location_disabled
            Problem.NoPosition -> R.string.error_no_position
            Problem.NavigationStart -> R.string.error_navigation_start
            Problem.NameTaken -> R.string.error_name_taken
            Problem.Library -> R.string.error_library
            Problem.RouteNotKept -> R.string.error_route_not_kept
            Problem.Backup -> R.string.error_backup
            Problem.MapTooLarge, Problem.MapDownload, Problem.MapWait -> mapProblemText(state.problem)
            Problem.PlaceUnread -> R.string.error_place_unread
            Problem.LinkUnreadable -> R.string.error_link_unreadable
            Problem.LinkNewer -> R.string.error_link_newer
            Problem.NothingRecorded -> R.string.record_nothing
            Problem.NothingToClose -> R.string.closed_nothing_ahead
            Problem.NoWayAroundClosure -> R.string.closed_no_way
            Problem.PlacesFull -> R.string.error_places_full
            Problem.NoRoad -> R.string.error_no_road
            Problem.TooFar -> R.string.error_too_far
            Problem.NoRoadAround -> R.string.error_no_road_around
            Problem.NearestOpenRoad -> R.string.nearest_open_road
            Problem.InsideZone -> R.string.error_inside_zone
            Problem.ZoneNeedsRegion -> R.string.error_zone_needs_region
            Problem.LowEmissionInside -> R.string.low_emission_ends_inside
            Problem.LowEmissionNeedsRegion -> R.string.low_emission_needs_region
            Problem.LowEmissionNoWay -> R.string.low_emission_no_way
            Problem.LowEmissionUnknown -> R.string.low_emission_unknown
            Problem.RoadService -> R.string.error_road_service
            Problem.Other -> R.string.error_generic
            null -> quietText(state, lowWindow = lowWindow(LocalConfiguration.current))
        }
    return text?.let { stringResource(it) }
}

/** Why a map was not downloaded. */
@StringRes
internal fun mapProblemText(problem: Problem): Int =
    when (problem) {
        Problem.MapTooLarge -> R.string.error_map_too_large
        Problem.MapWait -> R.string.error_map_wait
        else -> R.string.error_map_download
    }

/** A window lower than this, in dp, has no room over its map for a notice under the turn. */
private const val LOW_WINDOW = 600

/** What twice the letters add to it, for the turn and the notice grow with them. */
private const val LOW_WINDOW_LETTERS = 150

private fun lowWindow(window: Configuration): Boolean =
    window.screenHeightDp < LOW_WINDOW + LOW_WINDOW_LETTERS * (window.fontScale - 1f).coerceAtLeast(0f)

/** With nothing wrong: what the trip lacks, or what just went well. */
private fun quietText(
    state: UiState,
    /** The notice over the map may have no room there. */
    lowWindow: Boolean,
): Int? =
    when {
        lowWindow && state.phase == Phase.Driving && state.signalLost -> if (state.signalWeak) R.string.gps_weak else R.string.signal_lost
        state.phase == Phase.Driving && state.breakDue -> R.string.break_due
        state.voiceMissing -> R.string.speech_unavailable
        else -> state.note?.let(::noteText)
    }
