package app.drawnway.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.drawnway.R

/** One tap silences the voice and one brings it back, with no menu to open while moving. */
@Composable
internal fun MuteButton(
    muted: Boolean,
    onMute: () -> Unit,
) {
    FilledTonalIconButton(onClick = onMute, modifier = Modifier.size(56.dp)) {
        Icon(
            painterResource(if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume_on),
            contentDescription = stringResource(if (muted) R.string.unmute else R.string.mute),
        )
    }
}
