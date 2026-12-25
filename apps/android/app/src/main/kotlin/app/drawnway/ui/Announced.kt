package app.drawnway.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.R

/** Says [text] once to who uses a screen reader, when it comes on the screen and when it changes. */
@Composable
internal fun Announced(text: String) {
    Box(
        Modifier.size(1.dp).semantics {
            contentDescription = text
            liveRegion = LiveRegionMode.Polite
        },
    )
}

/**
 * Says by itself that the vehicle left the route, as the voice may be off. The distance on the banner
 * changes at every step, so the banner itself stays quiet.
 */
@Composable
internal fun AnnouncedOffRoute(
    offRoute: Boolean,
    modifier: Modifier = Modifier,
    banner: @Composable () -> Unit,
) {
    Box(modifier) {
        if (offRoute) Announced(stringResource(R.string.off_route))
        banner()
    }
}
