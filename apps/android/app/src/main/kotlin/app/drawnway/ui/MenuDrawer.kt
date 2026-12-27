package app.drawnway.ui

import androidx.compose.material3.DrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import app.drawnway.Phase
import app.drawnway.UiState
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/** A route or a place opened from a reminder or from another app is not left behind the menu. */
@Composable
internal fun ClosedByWhatOpens(
    shown: Any,
    drawer: DrawerState,
) {
    val now by rememberUpdatedState(shown)
    LaunchedEffect(drawer) {
        // Each in its own: a finger on the menu cancels a close, and must not end the watching.
        snapshotFlow { now }.drop(1).collect { launch { drawer.close() } }
    }
}

/** The page of saved places does not cover a trip, a route or a place opened from elsewhere, nor come back after it. */
@Composable
internal fun LeavesForWhatOpens(
    state: UiState,
    saved: MutableState<Boolean>,
) {
    LaunchedEffect(state.phase) { if (state.phase == Phase.Driving) saved.value = false }
    val now by rememberUpdatedState(state.route?.id to state.place?.point)
    LaunchedEffect(saved) {
        snapshotFlow { now }.drop(1).collect { (route, place) -> if (route != null || place != null) saved.value = false }
    }
}
