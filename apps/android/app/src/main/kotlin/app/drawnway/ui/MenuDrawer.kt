package app.drawnway.ui

import androidx.compose.material3.DrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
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
