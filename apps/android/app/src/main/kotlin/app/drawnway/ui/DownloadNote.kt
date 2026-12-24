package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.R
import app.drawnway.UiState

/**
 * Says something is on its way to the device. With no [share] the bar only shows work going
 * on: the speech engine, for one, gives no progress.
 */
@Composable
internal fun DownloadNote(
    text: String,
    share: Float?,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 4.dp,
        // Said once, when it appears: reading every step of the bar aloud would talk over the prompts.
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.width(IntrinsicSize.Max).padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Text(text, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
            if (share == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(progress = { share }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

/** That a voice is being fetched for later use. */
@Composable
internal fun VoiceDownload(
    state: UiState,
    modifier: Modifier = Modifier,
) {
    if (state.voiceDownloading) DownloadNote(stringResource(R.string.voice_downloading), null, modifier)
}

/** How much of a map is on the device already, while it is being fetched. */
@Composable
internal fun MapDownload(
    state: UiState,
    modifier: Modifier = Modifier,
) {
    state.mapDownload?.let { DownloadNote(stringResource(R.string.map_downloading), it, modifier) }
}
