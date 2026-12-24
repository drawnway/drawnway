package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.SavedRoute
import app.drawnway.TripTarget
import app.drawnway.UiState
import app.drawnway.placeText
import app.drawnway.usualAt
import java.time.LocalDate
import java.time.LocalDateTime

private const val NO_DAY = Long.MIN_VALUE

/** The trip the driver usually starts about now, to open with one tap. It never opens by itself. */
@Composable
internal fun UsualTrip(
    state: UiState,
    actions: PanelActions,
) {
    // Read again each time the app comes back: it may have been left open since the morning.
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LifecycleResumeEffect(Unit) {
        now = LocalDateTime.now()
        onPauseOrDispose { }
    }
    // Refused for the day, and not for good.
    var refusedOn by rememberSaveable { mutableLongStateOf(NO_DAY) }
    if (!state.preferences.learnTrips || state.resumable != null || refusedOn == now.toLocalDate().toEpochDay()) return
    remember(state.tripStarts, now) { state.tripStarts.usualAt(now) }?.let { target ->
        targetName(target, state.saved)?.let { Offer(it, { actions.open(target) }) { refusedOn = LocalDate.now().toEpochDay() } }
    }
}

/** Null for a route that is not in the library any more. */
@Composable
private fun targetName(
    target: TripTarget,
    saved: List<SavedRoute>,
): String? =
    when (target) {
        is TripTarget.Place -> target.pin.name ?: placeText(target.pin.point)
        is TripTarget.Route -> saved.firstOrNull { it.id == target.id }?.let { it.name ?: stringResource(R.string.unnamed_route) }
    }

@Composable
private fun Offer(
    name: String,
    onOpen: () -> Unit,
    onRefuse: () -> Unit,
) {
    Column {
        Text(stringResource(R.string.usual_trip), style = MaterialTheme.typography.titleMedium)
        Text(
            name,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = onOpen, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.usual_trip_open))
            }
            TextButton(onClick = onRefuse, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.permission_not_now))
            }
        }
    }
}

private fun PanelActions.open(target: TripTarget) {
    when (target) {
        is TripTarget.Place -> places.look(target.pin)
        is TripTarget.Route -> if (target.reversed) library.openReversed(target.id) else library.open(target.id)
    }
}

@Composable
internal fun LearnedTripChoices(
    preferences: Preferences,
    hasTrips: Boolean,
    onForget: () -> Unit,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    GroupTitle(stringResource(R.string.learned_trips))
    SwitchRow(stringResource(R.string.learned_trips_offer), preferences.learnTrips) { on -> change { it.copy(learnTrips = on) } }
    if (hasTrips) MenuRow(stringResource(R.string.learned_trips_forget), onClick = onForget)
}
