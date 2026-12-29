package app.drawnway.car

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.car.app.CarContext
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.Destination
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.Trip
import androidx.core.graphics.drawable.IconCompat
import app.drawnway.R
import app.drawnway.core.ShownDistance
import app.drawnway.core.Sign
import app.drawnway.signDrawable
import app.drawnway.ui.formatShown
import app.drawnway.ui.shownDuration
import app.drawnway.ui.signLabel
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

private const val SECONDS_PER_MINUTE = 60L

internal fun carIcon(
    carContext: CarContext,
    @DrawableRes icon: Int,
    /** The host leaves the picture of a message as it is drawn, black on its dark card, without a color of its own. */
    tint: CarColor = CarColor.DEFAULT,
): CarIcon =
    CarIcon
        .Builder(IconCompat.createWithResource(carContext, icon))
        .setTint(tint)
        .build()

internal fun carDistance(shown: ShownDistance): Distance = Distance.create(shown.amount, carUnit(shown))

internal fun written(
    words: Context,
    distance: ShownDistance,
): String = formatShown(distance, words.resources.configuration.locales[0])

/** "16 min" or "1 h 05 min", as the phone writes it. */
internal fun writtenTime(
    words: Context,
    seconds: Long,
): String {
    val shown = shownDuration(seconds.toDouble())
    return if (shown.hours == 0) {
        words.getString(R.string.duration_minutes, shown.minutes)
    } else {
        words.getString(R.string.duration_hours, shown.hours, shown.minutes)
    }
}

/**
 * Where the turn leads: what its sign says, or else the street.
 */
internal fun leadsTo(
    words: Context,
    turn: CarTurn,
): String? = turn.toward?.let { words.getString(R.string.banner_toward, it) } ?: turn.street?.takeIf(String::isNotBlank)

/** The sign with what the road signs add to it: the exit and where it leads. */
private fun cue(
    words: Context,
    turn: CarTurn,
    withStreet: Boolean,
): String {
    val exit =
        turn.roundaboutExit?.let { words.getString(R.string.banner_roundabout_exit, it) }
            ?: turn.exitNumber?.let { words.getString(R.string.banner_exit, it) }
    return listOfNotNull(
        words.getString(signLabel(turn.sign)),
        exit,
        leadsTo(words, turn.takeIf { withStreet } ?: turn.copy(street = null)),
    ).joinToString(" · ")
}

private fun maneuver(
    carContext: CarContext,
    sign: Sign,
): Maneuver =
    Maneuver
        .Builder(maneuverType(sign))
        .setIcon(carIcon(carContext, signDrawable(sign)))
        .build()

internal fun currentStep(
    carContext: CarContext,
    words: Context,
    turn: CarTurn,
    /** On the card the street is part of the text. The cluster shows the road of the step by itself. */
    onCard: Boolean,
): Step {
    val step = Step.Builder(cue(words, turn, withStreet = onCard)).setManeuver(maneuver(carContext, turn.sign))
    turn.street?.takeIf(String::isNotBlank)?.let(step::setRoad)
    return step.build()
}

internal fun thenStep(
    carContext: CarContext,
    words: Context,
    sign: Sign,
): Step = Step.Builder(words.getString(signLabel(sign))).setManeuver(maneuver(carContext, sign)).build()

/** What is left of the whole trip, or null when no time or distance is known. */
internal fun tripEstimate(view: CarView.Driving): TravelEstimate? {
    val left = view.notice.left ?: return null
    val minute = view.notice.arrival ?: return null
    val arrival = Instant.ofEpochSecond(minute * SECONDS_PER_MINUTE).atZone(ZoneId.systemDefault())
    return TravelEstimate
        .Builder(carDistance(left), arrival)
        .setRemainingTimeSeconds(view.secondsLeft ?: TravelEstimate.REMAINING_TIME_UNKNOWN)
        .build()
}

internal fun carTrip(
    carContext: CarContext,
    words: Context,
    view: CarView.Driving,
): Trip {
    val trip = Trip.Builder()
    view.turn?.let {
        val estimate = TravelEstimate.Builder(carDistance(it.distance), ZonedDateTime.now()).build()
        trip.addStep(currentStep(carContext, words, it, onCard = false), estimate)
    }
    tripEstimate(view)?.let {
        val name = view.destination?.takeIf(String::isNotBlank) ?: words.getString(R.string.unnamed_route)
        trip.addDestination(Destination.Builder().setName(name).build(), it)
    }
    return trip.build()
}
