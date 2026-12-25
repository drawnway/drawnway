package app.drawnway.ui

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.res.stringResource
import app.drawnway.R
import app.drawnway.core.FoundPlace

/** Runs what takes the whole screen, or changes the routes: at once, or after the trip was ended for it. */
internal val LocalWholeScreen = staticCompositionLocalOf<(() -> Unit) -> Unit> { { action -> action() } }

/** Told whether what is at the top of the window is dark, for the clock over it to be read. */
internal val LocalDarkTop = staticCompositionLocalOf<(Boolean) -> Unit> { {} }

/** Whether what is drawn here is in sight. The menu stays built while it is closed. */
internal val LocalInSight = compositionLocalOf { true }

/** Shows a place on the map from inside the menu, which gets out of its way. */
internal val LocalShowPlace = staticCompositionLocalOf<(FoundPlace) -> Unit> { {} }

/** On a trip, asks before anything in [content] that takes the whole screen, and ends the trip only on a yes. */
@Composable
internal fun AskingToEndTrip(
    driving: Boolean,
    endTrip: () -> Unit,
    content: @Composable () -> Unit,
) {
    var wanted by remember { mutableStateOf<(() -> Unit)?>(null) }
    val wholeScreen: (() -> Unit) -> Unit = remember(driving) { { action -> if (driving) wanted = action else action() } }
    CompositionLocalProvider(LocalWholeScreen provides wholeScreen, content = content)
    val action = wanted ?: return
    AlertDialog(
        onDismissRequest = { wanted = null },
        text = { Text(stringResource(R.string.end_trip_ask)) },
        confirmButton = {
            TextButton(
                onClick = {
                    wanted = null
                    // It may have arrived while this was asked.
                    if (driving) endTrip()
                    action()
                },
            ) { Text(stringResource(R.string.end_trip)) }
        },
        dismissButton = { TextButton(onClick = { wanted = null }) { Text(stringResource(R.string.cancel)) } },
    )
}

/** A row of the menu for what is not done on a trip: there it asks to end it first. */
@Composable
internal fun WholeScreenRow(
    label: String,
    action: () -> Unit,
) {
    val wholeScreen = LocalWholeScreen.current
    MenuRow(label) { wholeScreen(action) }
}
