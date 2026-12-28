package app.drawnway

import app.drawnway.core.Point

/** The trip the driver ends before its arrival, as it was at that moment. */
internal class CutShort(
    /** For the history. A trip that arrived is already in it. */
    val name: String?,
    val goingTo: Point?,
    val lastSeen: Point?,
    /** A demo is not a trip driven, so it stays out of the history. */
    val demo: Boolean,
    val free: Boolean,
    val recording: String?,
    /** Where the car's sound told that the vehicle was left. */
    val leftAt: Point? = null,
)

/** Null outside a trip. */
internal fun UiState.cutShort(
    lastSeen: Point?,
    leftAt: Point? = null,
): CutShort? =
    if (phase == Phase.Driving) {
        CutShort(route?.title, route?.toPlace, lastSeen, demo, freeDrive, recording, leftAt)
    } else {
        null
    }
