package app.drawnway.car

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.car.app.CarContext
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import app.drawnway.R
import app.drawnway.core.ShownDistance

/** What a button of the car screen asks for. */
internal enum class CarCommand(
    @StringRes val label: Int,
    /** Drawn in place of the label where the picture alone is plain, which leaves room for the others. */
    @DrawableRes val icon: Int? = null,
) {
    Refresh(R.string.car_refresh),
    Routes(R.string.car_routes),
    Places(R.string.car_places),
    Start(R.string.start),
    Close(R.string.close),
    Cancel(R.string.cancel),
    Go(R.string.car_choose),
    Next(R.string.car_next_route),
    Stop(R.string.stop),
    Pause(R.string.pause, R.drawable.ic_pause),

    /** In words, which the card of a paused trip names. */
    Resume(R.string.resume_continue),
    Follows(R.string.car_follows),
    WayBack(R.string.way_back),
    Repeat(R.string.car_repeat),
    Mute(R.string.notice_mute, R.drawable.ic_volume_on),
    Unmute(R.string.notice_unmute, R.drawable.ic_volume_off),
}

/** What the button says in [view]: the way asked for may lead to a charger. */
@StringRes
internal fun CarCommand.labelIn(view: CarView): Int {
    val toCharger = this == CarCommand.WayBack && view is CarView.Driving && view.toCharger
    return if (toCharger) R.string.ev_way_ask else label
}

/** The buttons of each view. The template takes four at most. */
internal fun carCommands(view: CarView): List<CarCommand> =
    when (view) {
        CarView.Connecting, CarView.Setup, CarView.Loading -> {
            listOf(CarCommand.Refresh)
        }

        is CarView.Home -> {
            listOf(CarCommand.Routes, CarCommand.Places)
        }

        CarView.Finding -> {
            listOf(CarCommand.Cancel)
        }

        is CarView.Choosing -> {
            listOfNotNull(CarCommand.Go.takeIf { view.canGo }, CarCommand.Next, CarCommand.Cancel)
        }

        is CarView.Preview -> {
            // Another route or place is one step back: a fourth button pushes Start under the card of the route.
            listOfNotNull(CarCommand.Start.takeIf { view.canStart }, CarCommand.Close)
        }

        is CarView.Driving -> {
            // The strip is set against its far edge. What comes and goes is first, so that nothing
            // else moves: a second tap on Pause must never fall on Stop.
            listOfNotNull(
                CarCommand.WayBack.takeIf { view.wayBack },
                // Muted there is no voice to answer, and with no turn ahead nothing to say.
                CarCommand.Follows.takeIf { view.turn != null && !view.notice.muted && !view.wayBack },
                CarCommand.Stop,
                if (view.notice.paused) CarCommand.Resume else CarCommand.Pause,
                if (view.notice.muted) CarCommand.Unmute else CarCommand.Mute,
            )
        }

        is CarView.Arrived -> {
            listOf(CarCommand.Close, CarCommand.Routes, CarCommand.Places)
        }
    }

/**
 * The buttons over the map beside the zoom, which the template draws as pictures alone. The last
 * instruction is said again from here: the other strip is full while driving.
 */
internal fun carMapCommands(view: CarView): List<CarCommand> {
    val spoken = view is CarView.Driving && view.turn != null && !view.notice.muted
    return listOfNotNull(CarCommand.Repeat.takeIf { spoken })
}

/** Builds the one template of the map screen. Any change to it counts as a refresh for the host. */
internal class CarTemplates(
    private val carContext: CarContext,
    private val words: Context,
    private val run: (CarCommand) -> Unit,
    private val zoom: (Int) -> Unit,
) {
    fun of(view: CarView): Template {
        val template =
            NavigationTemplate
                .Builder()
                .setActionStrip(actions(view))
                .setMapActionStrip(mapButtons(view))
        if (view is CarView.Driving) {
            driving(template, view)
        } else {
            template.setNavigationInfo(message(view))
        }
        return template.build()
    }

    private fun actions(view: CarView): ActionStrip {
        val strip = ActionStrip.Builder()
        for (command in carCommands(view)) {
            val action = Action.Builder().setOnClickListener { run(command) }
            command.icon?.let { action.setIcon(carIcon(carContext, it)) } ?: action.setTitle(words.getString(command.labelIn(view)))
            strip.addAction(action.build())
        }
        return strip.build()
    }

    private fun mapButtons(view: CarView): ActionStrip {
        val button = { icon: Int, steps: Int ->
            Action
                .Builder()
                .setIcon(carIcon(carContext, icon))
                .setOnClickListener { zoom(steps) }
                .build()
        }
        val strip =
            ActionStrip
                .Builder()
                .addAction(button(R.drawable.ic_car_zoom_in, 1))
                .addAction(button(R.drawable.ic_car_zoom_out, -1))
        for (command in carMapCommands(view)) {
            strip.addAction(
                Action
                    .Builder()
                    .setIcon(carIcon(carContext, R.drawable.ic_car_repeat))
                    .setOnClickListener { run(command) }
                    .build(),
            )
        }
        return strip.build()
    }

    private fun driving(
        template: NavigationTemplate.Builder,
        view: CarView.Driving,
    ) {
        tripEstimate(view)?.let(template::setDestinationTravelEstimate)
        val turn = view.turn
        if (turn == null) {
            template.setNavigationInfo(headline(view))
            return
        }
        val routing = RoutingInfo.Builder().setCurrentStep(currentStep(carContext, words, turn, onCard = true), carDistance(turn.distance))
        turn.then?.let { routing.setNextStep(thenStep(carContext, words, it)) }
        template.setNavigationInfo(routing.build())
    }

    /** The states of a trip with no turn to show, written as the notification writes them. */
    private fun headline(view: CarView.Driving): MessageInfo {
        val notice = view.notice
        val distance = notice.distance?.let { written(words, it) }
        val title =
            when {
                distance != null && notice.title == R.string.off_route -> words.getString(R.string.off_route_by, distance)
                else -> words.getString(notice.title)
            }
        val info = MessageInfo.Builder(title).setImage(carIcon(carContext, notice.icon, CarColor.YELLOW))
        val line = notice.note?.let { words.getString(it) } ?: notice.left?.let { words.getString(R.string.remaining, written(words, it)) }
        line?.let { info.setText(it) }
        return info.build()
    }

    private fun message(view: CarView): MessageInfo {
        val (title, text) = lines(view)
        val info = MessageInfo.Builder(title)
        text?.let { info.setText(it) }
        return info.build()
    }

    private fun lines(view: CarView): Pair<String, String?> =
        when (view) {
            CarView.Connecting, CarView.Loading -> say(R.string.car_loading) to null

            CarView.Setup -> say(R.string.car_setup_title) to say(R.string.car_setup_text)

            is CarView.Home -> say(R.string.app_name) to (view.problem?.let { say(carProblemText(it)) } ?: say(R.string.car_home_text))

            CarView.Finding -> say(R.string.road_finding) to null

            is CarView.Choosing -> choosing(view)

            is CarView.Preview -> preview(view)

            is CarView.Arrived -> say(R.string.arrived) to view.name

            // Written by [headline] and by the turn.
            is CarView.Driving -> say(view.notice.title) to null
        }

    private fun say(
        @StringRes text: Int,
    ): String = words.getString(text)

    private fun choosing(view: CarView.Choosing): Pair<String, String?> =
        words.getString(R.string.car_route_of, view.selected + 1, view.count) to timeAndLength(view.seconds, view.length)

    /** "16 min · 6.9 km", with what of the two is known. */
    private fun timeAndLength(
        seconds: Long?,
        length: ShownDistance?,
    ): String? =
        listOfNotNull(seconds?.let { writtenTime(words, it) }, length?.let { written(words, it) })
            .takeIf { it.isNotEmpty() }
            ?.joinToString(" · ")

    private fun preview(view: CarView.Preview): Pair<String, String?> {
        val text =
            when {
                !view.canStart -> words.getString(R.string.car_decide_on_phone)
                view.problem != null -> words.getString(carProblemText(view.problem))
                else -> timeAndLength(view.seconds, view.length)
            }
        return (view.name ?: words.getString(R.string.unnamed_route)) to text
    }
}
