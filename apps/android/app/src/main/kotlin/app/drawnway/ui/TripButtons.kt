package app.drawnway.ui

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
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
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        // Paused, the first button is the way back, so it is the filled one.
        if (paused) {
            Button(onClick = actions.resume, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
                Text(stringResource(R.string.resume_continue), fontSize = 18.sp, maxLines = 1)
            }
        } else {
            OutlinedButton(onClick = actions.pause, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
                Text(stringResource(R.string.pause), fontSize = 18.sp, maxLines = 1)
            }
        }
        // Ending a trip takes a second tap: the button sits where a thumb lands by accident.
        var ending by rememberSaveable { mutableStateOf(false) }
        OutlinedButton(onClick = { ending = true }, modifier = Modifier.weight(1f).heightIn(min = 56.dp)) {
            Text(stringResource(R.string.stop), fontSize = 18.sp, maxLines = 1)
        }
        if (ending) EndTripDialog(onEnd = actions.stop, onDismiss = { ending = false })
        if (timeLeft != null) ShareArrival(timeLeft, actions.share)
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
