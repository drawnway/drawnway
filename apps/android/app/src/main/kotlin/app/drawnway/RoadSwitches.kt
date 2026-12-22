package app.drawnway

import app.drawnway.core.Core
import app.drawnway.core.Update

/** Tells the core which kinds of road alert the driver wants, and what of the road's limit. */
internal fun Core.setRoadAlerts(
    chosen: Preferences,
    nowMs: ULong,
): Update {
    setCameraAlerts(chosen.cameraAlerts, nowMs)
    setRedLightAlerts(chosen.redLightAlerts, nowMs)
    setRoadLimitShown(chosen.roadLimits, chosen.roadLimitEstimates, nowMs)
    // The last one carries the state with every switch in force.
    return setZoneAlerts(chosen.zoneAlerts, nowMs)
}

internal fun Preferences.roadAlertSwitches(): List<Boolean> =
    listOf(cameraAlerts, redLightAlerts, zoneAlerts, roadLimits, roadLimitEstimates)
