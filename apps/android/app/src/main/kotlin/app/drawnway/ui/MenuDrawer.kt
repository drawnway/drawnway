package app.drawnway.ui

import androidx.compose.material3.DrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.drop

/** A route or a place opened from a reminder or from another app is not left behind the menu. */
@Composable
internal fun ClosedByWhatOpens(
    shown: Any,
    drawer: DrawerState,
) {
    val now by rememberUpdatedState(shown)
    LaunchedEffect(drawer) { snapshotFlow { now }.drop(1).collect { drawer.close() } }
}
