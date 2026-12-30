package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.drawnway.R

/** The main button of a route and, beside it, the one that shows the drive before it is made. */
@Composable
internal fun StartRow(
    label: String,
    onStart: () -> Unit,
    startable: Boolean,
    /** Null where there is no way to be shown. */
    onSimulate: (() -> Unit)?,
    simulable: Boolean,
) {
    if (onSimulate == null) return PrimaryButton(label, onStart, startable)
    val simulate = @Composable { modifier: Modifier ->
        OutlinedButton(onClick = onSimulate, enabled = simulable, modifier = modifier.heightIn(min = 64.dp)) {
            Text(stringResource(R.string.simulate), textAlign = TextAlign.Center)
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Where the words of the two would wrap letter by letter, one goes under the other.
        if (stacks(maxWidth.value, LocalDensity.current.fontScale)) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton(label, onStart, startable)
                simulate(Modifier.fillMaxWidth())
            }
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(Modifier.weight(START_SHARE)) { PrimaryButton(label, onStart, startable) }
                simulate(Modifier.weight(1f))
            }
        }
    }
}

/** The room of the main button, with the other one as the measure. */
private const val START_SHARE = 1.3f
