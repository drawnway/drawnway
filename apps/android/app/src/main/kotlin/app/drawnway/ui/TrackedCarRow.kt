package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.drawnway.R
import app.drawnway.Sighting
import app.drawnway.SightingAge
import app.drawnway.TrackerActions
import app.drawnway.TrackerState
import app.drawnway.core.FoundPlace
import app.drawnway.sightingAge
import kotlinx.coroutines.delay

private const val AGE_TICK_MS = 30_000L
private const val REFRESH_MS = 30_000L

/** Slower than this, a tracker is standing: its position wanders a little. */
private const val MOVING_KPH = 5.0

/**
 * On the first screen and on the page of the vehicle, once the tracker is set up: the button that locates the vehicle and,
 * when it was found, how long ago it was seen there and the way to it.
 */
@Composable
internal fun TrackedCarRow(
    tracker: TrackerState,
    actions: TrackerActions,
    show: (FoundPlace) -> Unit,
) {
    if (!tracker.ready) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        val car = tracker.car
        if (car != null) CarFound(car, actions, show)
        FilledTonalButton(
            onClick = actions.locate,
            enabled = !tracker.busy,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        ) {
            Text(stringResource(if (tracker.busy) R.string.tracker_checking else R.string.tracker_locate))
        }
        tracker.problem?.let { TrackerProblemText(it) }
    }
}

@Composable
private fun CarFound(
    car: Sighting,
    actions: TrackerActions,
    show: (FoundPlace) -> Unit,
) {
    // The age goes on growing while the screen stays open.
    val now by produceState(System.currentTimeMillis(), car) {
        while (true) {
            value = System.currentTimeMillis()
            delay(AGE_TICK_MS)
        }
    }
    val refresh by rememberUpdatedState(actions.refresh)
    val owner = LocalLifecycleOwner.current
    // A vehicle that moves is followed while it is looked at, and nobody is asked behind the driver's back.
    val inSight = LocalInSight.current
    LaunchedEffect(owner, inSight) {
        if (!inSight) return@LaunchedEffect
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                delay(REFRESH_MS)
                refresh()
            }
        }
    }
    val age = sightingAge(car.seenAtMs, now)
    val name = stringResource(R.string.tracker_car)
    Text(
        ageText(age),
        style = MaterialTheme.typography.titleMedium,
        color = if (age is SightingAge.Days) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    car.speedKph?.takeIf { it >= MOVING_KPH }?.let { speed ->
        val units = LocalUnits.current
        Text(stringResource(R.string.tracker_moving, "${shownSpeed(speed, units)} ${speedUnit(units)}"))
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        // The card of the place offers the road route and the straight line, as for any place.
        Button(
            onClick = { show(FoundPlace(name, "", car.point)) },
            modifier = Modifier.weight(1f).heightIn(min = 56.dp),
        ) {
            Text(stringResource(R.string.tracker_go))
        }
        TextButton(onClick = actions.dismiss, modifier = Modifier.heightIn(min = 56.dp)) { Text(stringResource(R.string.close)) }
    }
}

@Composable
private fun ageText(age: SightingAge): String =
    when (age) {
        SightingAge.Now -> stringResource(R.string.tracker_seen_now)
        is SightingAge.Minutes -> pluralStringResource(R.plurals.tracker_seen_minutes, age.count, age.count)
        is SightingAge.Hours -> pluralStringResource(R.plurals.tracker_seen_hours, age.count, age.count)
        is SightingAge.Days -> pluralStringResource(R.plurals.tracker_seen_days, age.count, age.count)
    }
