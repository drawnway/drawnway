package app.drawnway

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import app.drawnway.core.Forbidden
import app.drawnway.ui.TripActions
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** The day and time of now, as the device writes them. */
internal fun Context.momentText(): String =
    DateUtils.formatDateTime(this, System.currentTimeMillis(), DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME)

/** How long a route started by voice waits for its check. */
private const val CHECK_WITHIN_MS = 6_000L

/** What the driver can ask of a trip under way. */
internal fun tripActions(
    service: NavigationService,
    share: (String) -> Unit,
): TripActions {
    val session = service.session
    return TripActions(
        stop = service::stopNavigation,
        pause = session::pause,
        resume = session::resume,
        repeat = session::repeatPrompt,
        closeNotice = session::closeNotice,
        share = share,
        skipStop = session.roadTrips::skipStop,
        wayBack = WayBackActions(session.wayBack.shown, session.wayBack::ask, session.wayBack::dismiss),
        closed = session.closures::tell,
        electric = session.electric.actions,
    )
}

/** Opens the calculated route selected and starts on it, or on a demo of it, with no tap in between. */
@Composable
internal fun goNowAction(
    session: DriveSession,
    state: UiState,
    start: (demo: Boolean) -> Unit,
): (demo: Boolean) -> Unit {
    var going by rememberSaveable { mutableStateOf(false) }
    var asDemo by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(going, state.phase) {
        if (!going || state.phase == Phase.Loading) return@LaunchedEffect
        going = false
        // One that did not open says why, and nothing starts.
        if (state.phase == Phase.Ready && state.route?.calculated == true) start(asDemo)
    }
    return remember(session) {
        { demo ->
            asDemo = demo
            session.roadTrips.actions.go()
            going = session.state.value.phase == Phase.Loading
        }
    }
}

/**
 * Opens a saved route and starts on it. One with a stretch forbidden by law, or with something to
 * ask, stays on the screen with its question. The check gets a moment to find that out.
 */
@Composable
internal fun startNowAction(
    session: DriveSession,
    state: UiState,
    start: () -> Unit,
): (String) -> Unit {
    var wanted by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(wanted, state.phase) {
        val id = wanted
        if (id == null || state.phase == Phase.Loading || state.phase == Phase.Driving) return@LaunchedEffect
        if (state.phase == Phase.Ready && state.route?.id == id) {
            withTimeoutOrNull(CHECK_WITHIN_MS) { session.state.first { it.isChecked() } }
            if (session.state.value.startsUnasked(id)) start()
        }
        wanted = null
    }
    return remember(session) { { id -> if (session.open(RouteSource.Saved(id))) wanted = id } }
}

private fun UiState.isChecked(): Boolean = routeCheck.of(route).let { it.check != null || it.failure != null }

/** Whether the route [id] is ready and nothing about it waits for an answer. */
internal fun UiState.startsUnasked(id: String): Boolean =
    phase == Phase.Ready && route?.id == id && (routeCheck.of(route).problems.isEmpty() || route.corrected) && forbidden() == Forbidden.NONE
