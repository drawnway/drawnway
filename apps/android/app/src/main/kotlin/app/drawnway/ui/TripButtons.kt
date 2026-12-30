package app.drawnway.ui

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.drawnway.R

/** Under the trip: pause or continue, end it, and send the arrival time once there is one. */
@Composable
internal fun TripButtons(
    paused: Boolean,
    timeLeft: Double?,
    actions: TripActions,
) {
    // Ending a trip takes a second tap: the button sits where a thumb lands by accident.
    var ending by rememberSaveable { mutableStateOf(false) }
    // With large text or in a narrow panel two labels side by side are cut short, so each button takes a row.
    BoxWithConstraints {
        val fontScale = LocalDensity.current.fontScale
        if (fontScale >= STACKED_FONT_SCALE || stacks(maxWidth.value, fontScale)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PauseButton(paused, actions, Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    StopButton(Modifier.weight(1f)) { ending = true }
                    if (timeLeft != null) ShareArrival(timeLeft, actions.share)
                }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                PauseButton(paused, actions, Modifier.weight(1f))
                StopButton(Modifier.weight(1f)) { ending = true }
                if (timeLeft != null) ShareArrival(timeLeft, actions.share)
            }
        }
    }
    if (ending) EndTripDialog(onEnd = actions.stop, onDismiss = { ending = false })
}

internal const val STACKED_FONT_SCALE = 1.5f

/** Less at the sides than usual: on a narrow phone three buttons share the row, and the labels must stay whole. */
private val LABEL_ROOM = PaddingValues(horizontal = 8.dp, vertical = 8.dp)

@Composable
private fun PauseButton(
    paused: Boolean,
    actions: TripActions,
    modifier: Modifier = Modifier,
) {
    // Paused, this button is the way back, so it is the filled one.
    if (paused) {
        Button(onClick = actions.resume, modifier = modifier.heightIn(min = 56.dp), contentPadding = LABEL_ROOM) {
            Text(stringResource(R.string.resume_continue), fontSize = 18.sp, maxLines = 1)
        }
    } else {
        OutlinedButton(onClick = actions.pause, modifier = modifier.heightIn(min = 56.dp), contentPadding = LABEL_ROOM) {
            Text(stringResource(R.string.pause), fontSize = 18.sp, maxLines = 1)
        }
    }
}

@Composable
private fun StopButton(
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    OutlinedButton(onClick = onClick, modifier = modifier.heightIn(min = 56.dp), contentPadding = LABEL_ROOM) {
        Text(stringResource(R.string.stop), fontSize = 18.sp, maxLines = 1)
    }
}

@Composable
private fun EndTripDialog(
    onEnd: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.end_trip_title)) },
        confirmButton = { TextButton(onClick = onEnd, modifier = Modifier.heightIn(min = 56.dp)) { Text(stringResource(R.string.stop)) } },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 56.dp)) { Text(stringResource(R.string.keep_driving)) }
        },
    )
}

/** Sends the time the trip should end to whoever is waiting. */
@Composable
private fun ShareArrival(
    timeLeftSeconds: Double,
    share: (String) -> Unit,
) {
    val resources = LocalResources.current
    val twentyFourHours = DateFormat.is24HourFormat(LocalContext.current)
    // Written when it is sent, from the time it is then: not once per position for a tap that may never come.
    val send = { share(resources.getString(R.string.arrival_message, arrivalText(resources, twentyFourHours, timeLeftSeconds))) }
    FilledTonalIconButton(onClick = send, modifier = Modifier.size(56.dp)) {
        Icon(painterResource(R.drawable.ic_share), contentDescription = stringResource(R.string.share_arrival))
    }
}
