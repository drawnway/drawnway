package app.drawnway.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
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
import app.drawnway.NearbyTarget
import app.drawnway.Phase
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.VoiceSearchState
import app.drawnway.core.CommandAnswer
import app.drawnway.core.CommandRefusal
import app.drawnway.core.NamedRoute
import app.drawnway.core.SpokenAction
import app.drawnway.core.VoiceCommand
import app.drawnway.core.agreedCommand
import app.drawnway.core.heardCommand
import app.drawnway.coreLanguage
import app.drawnway.ownRoutes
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
 * The microphone that takes a command. The core understands what is heard, and what changes a trip
 * is repeated and waits for a yes, by a tap or by voice. Nothing shows on a phone that cannot listen.
 */
@Composable
internal fun CommandMic(
    state: UiState,
    panel: PanelActions,
    onOpenMenu: () -> Unit,
    /** What the microphone sits in. Not drawn on a phone that cannot listen. */
    frame: @Composable (@Composable () -> Unit) -> Unit = { it() },
) {
    val language =
        LocalResources.current.configuration.locales[0]
            .toLanguageTag()
    val reach = CommandReach(panel, onOpenMenu, LocalRefused.current)
    val talk = remember { CommandTalk() }
    LaunchedEffect(state.phase) { talk.tripChanged() }
    val hear = { text: String -> talk.heard(text, language, state, reach) }
    val voice = rememberVoiceInput(hear)
    val choice = LocalPhoneVoice.current
    val mic = @Composable { Mic(voice, choice.allowed, choice.allow, hear, R.string.command_say, talk::listen) }
    if (voice != null || phoneListens()) frame(mic)
    // On a phone whose own voice screen listens there is nothing to show until it has heard.
    if (!talk.shown || (voice == null && talk.answer == null)) return
    CommandDialog(
        voice,
        talk.answer,
        state.phase == Phase.Driving,
        mic,
        onYes = { talk.agree(state, reach) },
        onRoute = { talk.ask(VoiceCommand.UseRoute(it)) },
        panel.menu.sampleVoice,
    ) {
        voice?.stop()
        talk.dismiss()
    }
}

/** What was heard and what the app answered, while the dialog of the command is up. */
@Stable
private class CommandTalk {
    var answer by mutableStateOf<CommandAnswer?>(null)
        private set
    var shown by mutableStateOf(false)
        private set

    fun listen() {
        // The question stays up while its answer is listened for.
        if (answer !is CommandAnswer.Ask) answer = null
        shown = true
    }

    /** A trip ended or began, here or on the car's screen: a yes would not be about the one asked of. */
    fun tripChanged() {
        if (answer is CommandAnswer.Ask) dismiss()
    }

    fun dismiss() {
        answer = null
        shown = false
    }

    /** One of the routes that go by the name said was picked. */
    fun ask(command: VoiceCommand) {
        answer = CommandAnswer.Ask(command)
    }

    fun heard(
        text: String,
        languageTag: String,
        state: UiState,
        reach: CommandReach,
    ) {
        val routes = state.ownRoutes.mapNotNull { route -> route.title?.let { NamedRoute(route.id, it) } }
        val asked = (answer as? CommandAnswer.Ask)?.command
        val driving = state.phase == Phase.Driving
        settle(heardCommand(text, coreLanguage(languageTag), routes, asked, driving, state.route != null), state, reach)
    }

    fun agree(
        state: UiState,
        reach: CommandReach,
    ) {
        val asked = (answer as? CommandAnswer.Ask)?.command ?: return
        settle(agreedCommand(asked, state.phase == Phase.Driving, state.route != null), state, reach)
    }

    private fun settle(
        next: CommandAnswer,
        state: UiState,
        reach: CommandReach,
    ) {
        when (next) {
            is CommandAnswer.Do -> {
                dismiss()
                reach.perform(next.command, state.phase)
            }

            CommandAnswer.Drop -> {
                dismiss()
            }

            else -> {
                answer = next
                shown = true
            }
        }
    }
}

/** The microphone over the map of a trip. */
@Composable
internal fun FloatingCommandMic(
    state: UiState,
    panel: PanelActions,
    onOpenMenu: () -> Unit,
) {
    CommandMic(state, panel, onOpenMenu) { mic ->
        Surface(shape = CircleShape, shadowElevation = 6.dp, modifier = Modifier.size(56.dp)) { mic() }
    }
}

@Composable
private fun CommandDialog(
    voice: VoiceInput?,
    answer: CommandAnswer?,
    driving: Boolean,
    mic: @Composable () -> Unit,
    onYes: () -> Unit,
    onRoute: (NamedRoute) -> Unit,
    say: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val text = answer?.let { answerText(it, driving) }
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
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (answer is CommandAnswer.Which) {
                    answer.routes.forEach { route ->
                        FilledTonalButton(onClick = { onRoute(route) }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                            Text(route.name)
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
private fun answerText(
    answer: CommandAnswer,
    driving: Boolean,
): String? =
    when (answer) {
        is CommandAnswer.Do, CommandAnswer.Drop -> {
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
                        // Said before the yes: the trip under way ends with it.
                        if (driving) R.string.command_use_ends else R.string.command_use,
                        command.route.name,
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
        CommandRefusal.NOT_UNDERSTOOD -> R.string.command_unknown
        CommandRefusal.NO_SUCH_ROUTE -> R.string.command_no_route
        CommandRefusal.ONLY_ON_TRIP -> R.string.command_on_trip
        CommandRefusal.ONLY_OFF_TRIP -> R.string.command_off_trip
        CommandRefusal.NEEDS_ROUTE -> R.string.command_needs_route
    }

private fun CommandReach.perform(
    command: VoiceCommand,
    phase: Phase,
) {
    when (command) {
        is VoiceCommand.UseRoute -> {
            val id = command.route.id
            if (phase == Phase.Driving) {
                // No route opens over a trip. Whoever is driving said yes to this one, and it goes on with it.
                panel.trip.stop()
                panel.library.startNow(id)
            } else {
                panel.library.open(id)
            }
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
        SpokenAction.PAUSE -> panel.trip.pause()
        SpokenAction.RESUME -> panel.trip.resume()
        SpokenAction.STOP -> panel.trip.stop()
        SpokenAction.MUTE, SpokenAction.UNMUTE -> panel.menu.change { it.copy(muted = action == SpokenAction.MUTE) }
        SpokenAction.FUEL -> panel.nearby.pick(NearbyTarget.Fuel)
        SpokenAction.PARKING -> panel.nearby.pick(NearbyTarget.Parking)
        SpokenAction.CHARGING -> panel.nearby.pick(NearbyTarget.Charging)
        SpokenAction.FOOD -> panel.nearby.pick(NearbyTarget.Food)
        SpokenAction.MENU -> openMenu()
        SpokenAction.AVOIDED_PLACES -> refused.open()
        SpokenAction.SEARCH -> panel.search()
        SpokenAction.YES, SpokenAction.NO -> Unit
    }
}
