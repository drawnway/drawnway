package app.drawnway.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.R

/** Tells that the road ahead is closed. It is asked once more, for the button sits where a thumb may land. */
@Composable
internal fun RoadClosedButton(
    ownRoute: Boolean,
    closing: Boolean,
    onClosed: () -> Unit,
    /** Kept by whoever places the button, which may move as the phone is turned. */
    asked: MutableState<Boolean>,
) {
    var asking by asked
    FilledTonalIconButton(onClick = { asking = true }, enabled = !closing, modifier = Modifier.size(56.dp)) {
        val label = stringResource(R.string.closed_ahead)
        if (closing) {
            CircularProgressIndicator(Modifier.size(24.dp).semantics { contentDescription = label })
        } else {
            Icon(painterResource(R.drawable.ic_closed), contentDescription = label)
        }
    }
    if (!asking) return
    AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text(stringResource(R.string.closed_ask)) },
        text = {
            val told = stringResource(if (ownRoute) R.string.closed_own_route else R.string.closed_calculated)
            Text(told, Modifier.verticalScroll(rememberScrollState()))
        },
        confirmButton = {
            val confirm = {
                asking = false
                onClosed()
            }
            Button(onClick = confirm, modifier = Modifier.heightIn(min = 56.dp)) { Text(stringResource(R.string.closed_confirm)) }
        },
        dismissButton = {
            TextButton(onClick = { asking = false }, modifier = Modifier.heightIn(min = 56.dp)) { Text(stringResource(R.string.cancel)) }
        },
    )
}
