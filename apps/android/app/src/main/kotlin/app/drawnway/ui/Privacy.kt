package app.drawnway.ui

import android.app.ActivityManager
import android.util.Log
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.WayBackChoice
import app.drawnway.learningTaken

/** What can be wiped on its own, each asked about first. */
private enum class Wipe(
    val label: Int,
    val question: Int,
) {
    Recent(R.string.privacy_clear_recent, R.string.privacy_clear_recent_title),
    Trips(R.string.trips_clear, R.string.trips_clear_title),
    Routes(R.string.privacy_clear_routes, R.string.privacy_clear_routes_title),
    Learned(R.string.privacy_clear_learned, R.string.privacy_clear_learned_title),
    Everything(R.string.privacy_erase, R.string.privacy_erase_title),
}

/** What leaves the phone and what is kept on it, each with its switch or its way to be wiped, and the notice in full. */
@Composable
internal fun PrivacyDialog(
    preferences: Preferences,
    actions: MenuActions,
    onDismiss: () -> Unit,
) {
    var reading by rememberSaveable { mutableStateOf(false) }
    var wiping by rememberSaveable { mutableStateOf<Wipe?>(null) }
    val context = LocalContext.current
    PageDialog(onDismiss) { close ->
        Column {
            PageTitle(stringResource(R.string.privacy), onBack = close)
            Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding()) {
                Flows(preferences, actions.change)
                GroupTitle(stringResource(R.string.privacy_kept))
                for (wipe in Wipe.entries) MenuRow(stringResource(wipe.label), onClick = { wiping = wipe })
                MenuRow(stringResource(R.string.privacy_read), onClick = { reading = true })
            }
        }
        if (reading) LegalDialog(LegalText.Privacy, onDismiss = { reading = false })
        wiping?.let { wipe ->
            WipeQuestion(wipe, onDismiss = { wiping = null }) {
                wiping = null
                when (wipe) {
                    Wipe.Recent -> {
                        actions.clearRecent()
                    }

                    Wipe.Trips -> {
                        actions.clearTrips()
                    }

                    Wipe.Routes -> {
                        actions.clearRoutes()
                    }

                    Wipe.Learned -> {
                        actions.forgetLearned()
                        actions.forgetMissed()
                        actions.change { it.copy(takenFor = emptyList()) }
                    }

                    // The system stops the app and leaves it as it was on the day it was installed.
                    Wipe.Everything -> {
                        val erased = context.getSystemService(ActivityManager::class.java)?.clearApplicationUserData() == true
                        if (!erased) Log.w("Privacy", "The system did not erase the data")
                    }
                }
            }
        }
    }
}

/** What the app sends or reads by itself. What is sent only at a tap needs no switch: the notice names it. */
@Composable
private fun Flows(
    preferences: Preferences,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    GroupTitle(stringResource(R.string.privacy_leaves))
    SwitchRow(stringResource(R.string.lookups_switch), preferences.onlineLookups) { on -> change { it.copy(onlineLookups = on) } }
    SwitchRow(stringResource(R.string.privacy_way_back), preferences.wayBack != WayBackChoice.Never) { on ->
        change { it.copy(wayBack = if (on) WayBackChoice.Automatic else WayBackChoice.Never) }
    }
    if (preferences.calendarDrives) {
        SwitchRow(stringResource(R.string.calendar_switch), true) { change { it.copy(calendarDrives = false) } }
    }
    Note(stringResource(R.string.privacy_on_tap))
    GroupTitle(stringResource(R.string.privacy_learns))
    SwitchRow(stringResource(R.string.learned_trips_offer), preferences.learnTrips) { on -> change { it.copy(learnTrips = on) } }
    SwitchRow(stringResource(R.string.usual_first), preferences.usualFirst) { on -> change { it.learningTaken(on) } }
    SwitchRow(stringResource(R.string.missed_turns_earlier), preferences.missedTurns) { on -> change { it.copy(missedTurns = on) } }
}

@Composable
private fun WipeQuestion(
    wipe: Wipe,
    onDismiss: () -> Unit,
    onWipe: () -> Unit,
) {
    val told =
        when (wipe) {
            Wipe.Everything -> R.string.privacy_erase_text
            Wipe.Routes -> R.string.privacy_clear_routes_text
            Wipe.Recent, Wipe.Trips, Wipe.Learned -> null
        }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(wipe.question)) },
        text = told?.let { { Text(stringResource(it)) } },
        confirmButton = {
            TextButton(onClick = onWipe) {
                Text(
                    stringResource(wipe.label),
                    color = if (told != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
