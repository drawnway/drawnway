package app.drawnway.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.CommandAnswer
import app.drawnway.CommandRefusal
import app.drawnway.NearbyTarget
import app.drawnway.Phase
import app.drawnway.R
import app.drawnway.SavedRoute
import app.drawnway.SpokenAction
import app.drawnway.UiState
import app.drawnway.VoiceCommand
import app.drawnway.VoiceSearchState
import app.drawnway.answerTo
import app.drawnway.heardCommand
import app.drawnway.voiceGrammar
import kotlinx.coroutines.delay

/** Long enough to read a line and look back at the road. */
private const val REFUSAL_SHOWN_MS = 6_000L

/** What the commands reach besides the panel. */
private class CommandReach(
    val panel: PanelActions,
    val openMenu: () -> Unit,
    val refused: RefusedHandle,
)

/**
 * The microphone that takes a command. What is heard is matched with a fixed list of phrases, and
 * what changes a trip is repeated and waits for a yes, by a tap or by voice. Nothing shows on a
 * phone that cannot listen.
 */
@Composable
internal fun CommandMic(
    state: UiState,
    panel: PanelActions,
    onOpenMenu: () -> Unit,
) {
    var answer by remember { mutableStateOf<CommandAnswer?>(null) }
    var shown by remember { mutableStateOf(false) }
    val language =
        LocalResources.current.configuration.locales[0]
            .language
    val reach = CommandReach(panel, onOpenMenu, LocalRefused.current)
    val settle = { command: VoiceCommand? ->
        when (val next = answerTo(command, state.phase, state.route != null)) {
            is CommandAnswer.Do -> {
                answer = null
                shown = false
                reach.perform(next.command, state.phase)
            }

            else -> {
                answer = next
                shown = true
            }
        }
    }
    val agree = {
        val asked = (answer as? CommandAnswer.Ask)?.command
        answer = null
        shown = false
        // The trip may have ended while this was asked.
        if (asked != null &&
            answerTo(asked, state.phase, state.route != null) == CommandAnswer.Ask(asked)
        ) {
            reach.perform(asked, state.phase)
        }
    }
    val dismiss = {
        answer = null
        shown = false
    }
    val hear = { text: String ->
        val command = heardCommand(text, voiceGrammar(language), state.saved)
        val asking = answer is CommandAnswer.Ask
        when {
            asking && command == VoiceCommand.Plain(SpokenAction.Yes) -> agree()
            asking && command == VoiceCommand.Plain(SpokenAction.No) -> dismiss()
            else -> settle(command)
        }
    }
    val voice = rememberVoiceInput(hear)
    val choice = LocalPhoneVoice.current
    val mic =
        @Composable {
            Mic(voice, choice.allowed, choice.allow, hear, R.string.command_say) {
                // The question stays up while its answer is listened for.
                if (answer !is CommandAnswer.Ask) answer = null
                shown = true
            }
        }
    mic()
    // On a phone whose own voice screen listens there is nothing to show until it has heard.
    if (!shown || (voice == null && answer == null)) return
    CommandDialog(voice, answer, mic, onYes = agree, onRoute = { settle(VoiceCommand.UseRoute(listOf(it))) }, panel.menu.sampleVoice) {
        voice?.stop()
        dismiss()
    }
}

/** The microphone over the map of a trip. */
@Composable
internal fun FloatingCommandMic(
    state: UiState,
    panel: PanelActions,
    onOpenMenu: () -> Unit,
) {
    if (!canListen()) return
    Surface(shape = CircleShape, shadowElevation = 6.dp, modifier = Modifier.size(56.dp)) { CommandMic(state, panel, onOpenMenu) }
}

@Composable
private fun CommandDialog(
    voice: VoiceInput?,
    answer: CommandAnswer?,
    mic: @Composable () -> Unit,
    onYes: () -> Unit,
    onRoute: (SavedRoute) -> Unit,
    say: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val text = answer?.let { answerText(it) }
    val listening = voice?.state == VoiceSearchState.Listening
    LaunchedEffect(answer, listening) {
        if (listening) return@LaunchedEffect
        text?.let(say)
        if (answer !is CommandAnswer.Refuse) return@LaunchedEffect
        delay(REFUSAL_SHOWN_MS)
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = text?.let { { Text(it, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (answer is CommandAnswer.Which) {
                    answer.routes.forEach { route ->
                        FilledTonalButton(onClick = { onRoute(route) }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                            Text(route.name.orEmpty())
                        }
                    }
                }
                if (answer == null || answer is CommandAnswer.Refuse) {
                    Text(stringResource(R.string.command_examples), style = MaterialTheme.typography.bodyLarge)
                }
                voice?.let { VoiceSearchStatus(it) }
                mic()
            }
        },
        confirmButton = {
            if (answer is CommandAnswer.Ask) {
                TextButton(onClick = onYes, modifier = Modifier.heightIn(min = 56.dp)) { Text(stringResource(R.string.command_yes)) }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 56.dp)) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun answerText(answer: CommandAnswer): String? =
    when (answer) {
        is CommandAnswer.Do -> {
            null
        }

        is CommandAnswer.Which -> {
            stringResource(R.string.command_which)
        }

        is CommandAnswer.Refuse -> {
            stringResource(answer.why.text())
        }

        is CommandAnswer.Ask -> {
            when (val command = answer.command) {
                is VoiceCommand.UseRoute -> {
                    stringResource(
                        R.string.command_use,
                        command.routes
                            .first()
                            .name
                            .orEmpty(),
                    )
                }

                else -> {
                    stringResource(R.string.end_trip_title)
                }
            }
        }
    }

@StringRes
private fun CommandRefusal.text(): Int =
    when (this) {
        CommandRefusal.NotUnderstood -> R.string.command_unknown
        CommandRefusal.NoSuchRoute -> R.string.command_no_route
        CommandRefusal.OnlyOnTrip -> R.string.command_on_trip
        CommandRefusal.OnlyOffTrip -> R.string.command_off_trip
        CommandRefusal.NeedsRoute -> R.string.command_needs_route
    }

private fun CommandReach.perform(
    command: VoiceCommand,
    phase: Phase,
) {
    when (command) {
        is VoiceCommand.UseRoute -> {
            // No route opens over a trip.
            if (phase == Phase.Driving) panel.trip.stop()
            panel.library.open(command.routes.first().id)
        }

        is VoiceCommand.AvoidStreet -> {
            refused.lookForStreet(command.name)
        }

        is VoiceCommand.Plain -> {
            perform(command.action)
        }
    }
}

private fun CommandReach.perform(action: SpokenAction) {
    when (action) {
        SpokenAction.Pause -> panel.trip.pause()
        SpokenAction.Resume -> panel.trip.resume()
        SpokenAction.Stop -> panel.trip.stop()
        SpokenAction.Mute, SpokenAction.Unmute -> panel.menu.change { it.copy(muted = action == SpokenAction.Mute) }
        SpokenAction.Fuel -> panel.nearby.pick(NearbyTarget.Fuel)
        SpokenAction.Parking -> panel.nearby.pick(NearbyTarget.Parking)
        SpokenAction.Charging -> panel.nearby.pick(NearbyTarget.Charging)
        SpokenAction.Food -> panel.nearby.pick(NearbyTarget.Food)
        SpokenAction.Menu -> openMenu()
        SpokenAction.AvoidedPlaces -> refused.open()
        SpokenAction.Search -> panel.search()
        SpokenAction.Yes, SpokenAction.No -> Unit
    }
}
