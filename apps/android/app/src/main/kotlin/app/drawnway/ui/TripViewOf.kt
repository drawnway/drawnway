package app.drawnway.ui

import app.drawnway.UiState
import app.drawnway.canSkipStop
import app.drawnway.signalTitle

/** What the driving panel is told of the trip. */
internal fun UiState.tripView(): TripView =
    TripView(paused, route?.lengthMeters?.takeIf { route.toPlace == null }, signalTitle(), demo, canSkipStop(), freeDrive)
