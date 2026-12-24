package app.drawnway

/** More routes than this are not read at a glance. */
private const val MAX_WHICH = 4

/** Why a command is not done. */
internal enum class CommandRefusal { NotUnderstood, NoSuchRoute, OnlyOnTrip, OnlyOffTrip, NeedsRoute }

internal sealed interface CommandAnswer {
    data class Do(
        val command: VoiceCommand,
    ) : CommandAnswer

    /** It changes the trip, so it waits for a yes. */
    data class Ask(
        val command: VoiceCommand,
    ) : CommandAnswer

    /** More than one route goes by the name. */
    data class Which(
        val routes: List<SavedRoute>,
    ) : CommandAnswer

    data class Refuse(
        val why: CommandRefusal,
    ) : CommandAnswer
}

/** What is done about a [command] as the app is now. */
internal fun answerTo(
    command: VoiceCommand?,
    phase: Phase,
    hasRoute: Boolean,
): CommandAnswer {
    val driving = phase == Phase.Driving
    return when (command) {
        null -> {
            CommandAnswer.Refuse(CommandRefusal.NotUnderstood)
        }

        is VoiceCommand.UseRoute -> {
            when (command.routes.size) {
                0 -> CommandAnswer.Refuse(CommandRefusal.NoSuchRoute)
                1 -> CommandAnswer.Ask(command)
                else -> CommandAnswer.Which(command.routes.take(MAX_WHICH))
            }
        }

        // The street is found and added by hand, which needs eyes on the screen.
        is VoiceCommand.AvoidStreet -> {
            command.unless(driving, CommandRefusal.OnlyOffTrip)
        }

        is VoiceCommand.Plain -> {
            answerTo(command, driving, hasRoute)
        }
    }
}

private fun answerTo(
    command: VoiceCommand.Plain,
    driving: Boolean,
    hasRoute: Boolean,
): CommandAnswer =
    when (command.action) {
        SpokenAction.Pause, SpokenAction.Resume -> command.unless(!driving, CommandRefusal.OnlyOnTrip)
        SpokenAction.Stop -> if (driving) CommandAnswer.Ask(command) else CommandAnswer.Refuse(CommandRefusal.OnlyOnTrip)
        SpokenAction.Mute, SpokenAction.Unmute, SpokenAction.Menu -> CommandAnswer.Do(command)
        SpokenAction.AvoidedPlaces, SpokenAction.Search -> command.unless(driving, CommandRefusal.OnlyOffTrip)
        SpokenAction.Yes, SpokenAction.No -> CommandAnswer.Refuse(CommandRefusal.NotUnderstood)
        else -> command.unless(!hasRoute, CommandRefusal.NeedsRoute)
    }

private fun VoiceCommand.unless(
    refused: Boolean,
    why: CommandRefusal,
): CommandAnswer = if (refused) CommandAnswer.Refuse(why) else CommandAnswer.Do(this)
