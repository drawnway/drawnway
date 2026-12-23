package app.drawnway

import app.drawnway.core.Core
import app.drawnway.core.Update

/** Tells the core which kinds of road alert the driver wants, what of the road's limit, and how to be led back. */
internal fun Core.setRoadAlerts(
    chosen: Preferences,
    nowMs: ULong,
): Update {
    setCameraAlerts(chosen.cameraAlerts, nowMs)
    setRedLightAlerts(chosen.redLightAlerts, nowMs)
    setBumpAlerts(chosen.bumpAlerts, nowMs)
    setCrossingAlerts(chosen.crossingAlerts, nowMs)
    setRoughAlerts(chosen.roughAlerts, nowMs)
    setRoadLimitShown(chosen.roadLimits, chosen.roadLimitEstimates, nowMs)
    setWayBackMode(chosen.wayBack.mode, nowMs)
    // The last one carries the state with every switch in force.
    return setZoneAlerts(chosen.zoneAlerts, nowMs)
}

/** All that [setRoadAlerts] tells the core. */
internal fun Preferences.roadAlertSwitches(): List<Any> =
    listOf(cameraAlerts, redLightAlerts, zoneAlerts, bumpAlerts, crossingAlerts, roughAlerts, roadLimits, roadLimitEstimates, wayBack)

/**
 * Whether the map service is asked about the roads of a route: for their limits, surface and junctions.
 * The junction picture alone does not ask: it is drawn from the map, and only gets better with the answer.
 */
internal fun Preferences.wantsRoadData(): Boolean = onlineLookups && (roadLimits || roughAlerts)

/** Whether cameras, lights, bumps and crossings are looked up, and drawn on the map. */
internal fun Preferences.wantsRoadMarks(): Boolean = onlineLookups && roadMarks
