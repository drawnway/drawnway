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
import app.drawnway.ui.TripActions

/** The day and time of now, as the device writes them. */
internal fun Context.momentText(): String =
    DateUtils.formatDateTime(this, System.currentTimeMillis(), DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME)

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

/** Opens the calculated route selected and starts on it, with no tap in between. */
@Composable
internal fun goNowAction(
    session: DriveSession,
    state: UiState,
    start: () -> Unit,
): () -> Unit {
    var going by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(going, state.phase) {
        if (!going || state.phase == Phase.Loading) return@LaunchedEffect
        going = false
        // One that did not open says why, and nothing starts.
        if (state.phase == Phase.Ready && state.route?.calculated == true) start()
    }
    return remember(session) {
        {
            session.roadTrips.actions.go()
            going = session.state.value.phase == Phase.Loading
        }
    }
}
