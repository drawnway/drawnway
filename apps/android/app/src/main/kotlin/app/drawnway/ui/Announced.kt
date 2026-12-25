package app.drawnway.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.R

/**
 * Says [text] once to who uses a screen reader, when it comes on the screen and when it changes. It has
 * to be drawn over what it stands on: what is covered is not told to the reader.
 */
@Composable
internal fun Announced(text: String) {
    // Put in after the node is there: a change of a node is announced, and a new node may not be.
    var said by remember { mutableStateOf("") }
    LaunchedEffect(text) { said = text }
    Box(
        Modifier.size(1.dp).semantics {
            contentDescription = said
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
        banner()
        if (offRoute) Announced(stringResource(R.string.off_route))
    }
}

/** An alert this much farther than the one before it is another one. A position does not jump so far. */
private const val ANOTHER_ALERT_M = 40.0

/** Tells an alert from the next one of the same name, which takes its place on the same card. */
internal data class AlertTurn(
    private val lastM: Double = Double.POSITIVE_INFINITY,
    private val odd: Boolean = false,
) {
    fun next(distanceM: Double?): AlertTurn =
        if (distanceM == null) this else AlertTurn(distanceM, odd = odd != (distanceM > lastM + ANOTHER_ALERT_M))

    /** [name], with an unseen mark at its end that comes and goes from one alert to the next. */
    fun spoken(name: String): String = if (odd) name + NO_BREAK_SPACE else name
}

private const val NO_BREAK_SPACE = '\u00A0'

/** What to announce of an alert whose place is told only by its distance. */
@Composable
internal fun rememberSpokenAlert(
    name: String,
    distanceM: Double?,
): String {
    val last = remember { arrayOf(AlertTurn()) }
    val turn = last[0].next(distanceM)
    // Kept only when this composition is the one shown.
    SideEffect { last[0] = turn }
    return turn.spoken(name)
}
