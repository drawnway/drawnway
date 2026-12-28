package app.drawnway.ui

import app.drawnway.UiState
import app.drawnway.canSkipStop
import app.drawnway.signalTitle

/** What the driving panel is told of the trip. */
internal fun UiState.tripView(): TripView =
    TripView(
        paused,
        route?.lengthMeters?.takeIf { route.toPlace == null },
        signalTitle(),
        demo,
        canSkipStop(),
        freeDrive,
        recording != null,
        ownRoute(),
        closing,
        findingRoad,
    )

/** Whether the trip follows a line, and if so whether it is the driver's own. Null with no line, which has no road ahead to close. */
private fun UiState.ownRoute(): Boolean? = route?.takeIf { it.toPlace == null && !demo && !freeDrive }?.let { !it.calculated }
