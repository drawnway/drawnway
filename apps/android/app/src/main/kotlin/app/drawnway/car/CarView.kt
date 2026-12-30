package app.drawnway.car

import androidx.annotation.StringRes
import app.drawnway.AlertLine
import app.drawnway.GuidanceNotice
import app.drawnway.Phase
import app.drawnway.Problem
import app.drawnway.R
import app.drawnway.Rounder
import app.drawnway.UiState
import app.drawnway.alertLine
import app.drawnway.core.DriveState
import app.drawnway.core.Forbidden
import app.drawnway.core.ShownDistance
import app.drawnway.core.Sign
import app.drawnway.forbidden
import app.drawnway.guidanceNotice
import app.drawnway.question
import app.drawnway.shownFor
import app.drawnway.toBeRecalculated
import kotlin.math.ceil

private const val SECONDS_PER_MINUTE = 60

/** The next turn as the car shows it. */
internal data class CarTurn(
    val sign: Sign,
    val then: Sign?,
    val distance: ShownDistance,
    val street: String?,
    val toward: String?,
    val exitNumber: String?,
    val roundaboutExit: Int?,
)

/**
 * What the car screen shows, already rounded: two that are equal look the same, so the host is
 * sent a new template only when one changes. It decides nothing about the trip.
 */
internal sealed interface CarView {
    /** The trip service is not bound yet. */
    data object Connecting : CarView

    /** The terms or the choice about lookups are still to be answered on the phone. */
    data object Setup : CarView

    data class Home(
        val problem: Problem?,
    ) : CarView

    /** A route file is being read. */
    data object Loading : CarView

    /** A road route was asked for and has not come yet. */
    data object Finding : CarView

    data class Choosing(
        val selected: Int,
        val count: Int,
        val length: ShownDistance?,
        /** False while a way through what the driver avoids is on the map: the phone lets it be driven or not. */
        val canGo: Boolean = true,
        /** Whole minutes, in seconds. Null when the route service told no time. */
        val seconds: Long? = null,
    ) : CarView

    data class Preview(
        val name: String?,
        /** Null for a trip straight to a place, which has no line to measure. */
        val length: ShownDistance?,
        /** False when the route enters a stretch the driver has to decide about first. */
        val canStart: Boolean,
        val problem: Problem?,
        val seconds: Long? = null,
    ) : CarView

    data class Driving(
        val notice: GuidanceNotice,
        /** Null off the route, paused, without a position, and with no turn ahead. */
        val turn: CarTurn?,
        /** Whole minutes, in seconds, rounded up. */
        val secondsLeft: Long?,
        val destination: String?,
        /** Off the route, with a way back to it to be asked for. */
        val wayBack: Boolean = false,
        /** That way leads to the charger the driver is headed for. */
        val toCharger: Boolean = false,
    ) : CarView

    data class Arrived(
        val name: String?,
    ) : CarView
}

internal fun carView(
    state: UiState,
    drive: DriveState?,
    setUp: Boolean,
    round: Rounder = ::shownFor,
    nowMillis: Long = System.currentTimeMillis(),
): CarView =
    when {
        state.phase == Phase.Driving -> drivingView(state, drive, round, nowMillis)
        !setUp -> CarView.Setup
        state.phase == Phase.Arrived -> CarView.Arrived(state.route?.title)
        state.phase == Phase.Loading -> CarView.Loading
        state.findingRoad -> CarView.Finding
        state.plan.choosing -> choosingView(state, round)
        state.phase == Phase.Ready && state.route != null -> previewView(state, round)
        else -> CarView.Home(state.problem)
    }

private fun drivingView(
    state: UiState,
    drive: DriveState?,
    round: Rounder,
    nowMillis: Long,
): CarView {
    val notice = guidanceNotice(state, drive, round, nowMillis) ?: return CarView.Home(state.problem)
    // A notice with a note of its own stands for a state with no turn to show.
    val turn =
        drive?.next?.takeIf { notice.note == null }?.let {
            CarTurn(
                sign = it.sign,
                then = it.then,
                distance = round(it.distanceM, state.preferences),
                street = it.street,
                toward = it.toward,
                exitNumber = it.exitNumber,
                roundaboutExit = it.roundaboutExit?.toInt(),
            )
        }
    return CarView.Driving(
        notice = notice,
        turn = turn,
        secondsLeft = drive?.timeLeftS?.takeIf { notice.arrival != null }?.let(::wholeMinutes),
        destination = state.route?.title,
        wayBack = drive?.wayBackOffered == true,
        toCharger = state.toCharger,
    )
}

private fun wholeMinutes(seconds: Double): Long = ceil(seconds.coerceAtLeast(0.0) / SECONDS_PER_MINUTE).toLong() * SECONDS_PER_MINUTE

/** Null for a time the route service did not tell. */
private fun toldMinutes(seconds: Double?): Long? = seconds?.takeIf { it > 0.0 }?.let(::wholeMinutes)

private fun choosingView(
    state: UiState,
    round: Rounder,
): CarView {
    val shown = state.plan.lookedAt?.choice ?: state.plan.chosen
    return CarView.Choosing(
        selected = state.plan.selected,
        count = state.plan.choices.size,
        length = shown?.let { round(it.lengthM, state.preferences) },
        canGo = state.plan.lookedAt == null,
        seconds = toldMinutes(shown?.timeS),
    )
}

private fun previewView(
    state: UiState,
    round: Rounder,
): CarView {
    val route = state.route
    return CarView.Preview(
        name = route?.title,
        length = route?.takeIf { it.toPlace == null }?.let { round(it.lengthMeters, state.preferences) },
        canStart = !state.needsDecision(),
        problem = state.problem,
        // One just calculated has its time with the choice it was, until it is saved.
        seconds =
            toldMinutes(
                route?.seconds ?: state.plan.chosen
                    ?.timeS
                    ?.takeIf { route?.calculated == true },
            ),
    )
}

/** The same wait the phone has before Start: a car cannot go there, and a way around may be had. */
private fun UiState.needsDecision(): Boolean {
    val forbidden = forbidden()
    return forbidden == Forbidden.FIRST || forbidden == Forbidden.CHOOSE || question().toBeRecalculated().isNotEmpty()
}

/** The road alert written over the car map, or null. */
internal fun carAlert(
    state: UiState,
    drive: DriveState?,
    round: Rounder = ::shownFor,
): AlertLine? = guidanceNotice(state, drive, round, 0L)?.let(::alertLine)

/** What the car says of a problem. It never asks for typing or for anything on the phone while moving. */
@StringRes
internal fun carProblemText(problem: Problem): Int =
    when (problem) {
        Problem.NoLocation -> R.string.car_problem_permission
        Problem.LocationOff -> R.string.car_problem_location_off
        Problem.NoGps, Problem.NoPosition -> R.string.car_problem_no_gps
        Problem.NoRoad, Problem.TooFar, Problem.NoRoadAround, Problem.InsideZone, Problem.ZoneNeedsRegion -> R.string.car_problem_no_road
        Problem.NearestOpenRoad -> R.string.nearest_open_road
        Problem.RoadService -> R.string.car_problem_road_service
        in Problem.LowEmissionInside..Problem.LowEmissionUnknown -> R.string.low_emission_ahead
        else -> R.string.car_problem_other
    }
