package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.drawnway.R

/** The large button that asks for a route. While one is worked out it says so and takes no other touch. */
@Composable
internal fun RouteButton(
    label: String,
    finding: Boolean,
    onClick: () -> Unit,
) {
    // Not a button out of reach but one at work, so its words stay easy to read.
    val colors =
        ButtonDefaults.buttonColors(
            disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant,
            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 64.dp), enabled = !finding, colors = colors) {
        if (finding) CircularProgressIndicator(Modifier.size(24.dp), color = LocalContentColor.current, strokeWidth = 3.dp)
        Text(
            if (finding) stringResource(R.string.road_finding) else label,
            fontSize = 20.sp,
            modifier =
                Modifier
                    .padding(start = if (finding) ButtonDefaults.IconSpacing else 0.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

/** That something asked for is on its way, for work with no known end. */
@Composable
internal fun Working(text: String) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Text(text, style = MaterialTheme.typography.bodyMedium)
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}
