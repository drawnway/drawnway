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
)

/** Null outside a trip. */
internal fun UiState.cutShort(lastSeen: Point?): CutShort? =
    if (phase == Phase.Driving) CutShort(route?.name, route?.toPlace, lastSeen, demo, freeDrive, recording) else null
