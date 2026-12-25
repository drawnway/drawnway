package app.drawnway.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import app.drawnway.DriveSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** The demo trip on the route that comes with the app. It lives as long as [scope], the one of the screen. */
@Composable
internal fun sampleAction(
    session: DriveSession,
    scope: CoroutineScope,
    start: () -> Unit,
): () -> Unit {
    val startNow by rememberUpdatedState(start)
    return remember(session, scope) { { scope.launch { session.sample.show { startNow() } } } }
}
