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
import app.drawnway.ui.signLabel
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

private const val SECONDS_PER_MINUTE = 60L

internal fun carIcon(
    carContext: CarContext,
    @DrawableRes icon: Int,
): CarIcon =
    CarIcon
        .Builder(IconCompat.createWithResource(carContext, icon))
        .setTint(CarColor.DEFAULT)
        .build()

internal fun carDistance(shown: ShownDistance): Distance = Distance.create(shown.amount, carUnit(shown))

internal fun written(
    words: Context,
    distance: ShownDistance,
): String = formatShown(distance, words.resources.configuration.locales[0])

/** The sign with what the road signs add to it: the exit and where it leads. */
private fun cue(
    words: Context,
    turn: CarTurn,
): String {
    val exit =
        turn.roundaboutExit?.let { words.getString(R.string.banner_roundabout_exit, it) }
            ?: turn.exitNumber?.let { words.getString(R.string.banner_exit, it) }
    val toward = turn.toward?.let { words.getString(R.string.banner_toward, it) }
    return listOfNotNull(words.getString(signLabel(turn.sign)), exit, toward).joinToString(" · ")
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
): Step {
    val step = Step.Builder(cue(words, turn)).setManeuver(maneuver(carContext, turn.sign))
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
        trip.addStep(currentStep(carContext, words, it), estimate)
    }
    tripEstimate(view)?.let {
        val name = view.destination?.takeIf(String::isNotBlank) ?: words.getString(R.string.unnamed_route)
        trip.addDestination(Destination.Builder().setName(name).build(), it)
    }
    return trip.build()
}
