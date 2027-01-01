package app.drawnway

import app.drawnway.core.AlertSound
import app.drawnway.core.Core
import app.drawnway.core.Update

/** Tells a core just made all that the driver has chosen. */
internal fun Core.follow(
    state: UiState,
    nowMs: ULong,
) {
    val chosen = state.preferences
    setUnits(chosen.coreUnits(), nowMs)
    setTalk(chosen.coreTalk(), nowMs)
    setSpeedLimit(chosen.speedAlertKph?.toUShort(), nowMs)
    setSpeedMargin(chosen, nowMs)
    setBreakReminder(chosen.breakAfterMin?.toUShort(), nowMs)
    setRoadAlerts(chosen, nowMs)
    setMissed(state, nowMs)
}

/** Tells the core which kinds of road alert the driver wants, what of the road's limit, and how to be led back. */
internal fun Core.setRoadAlerts(
    preferences: Preferences,
    nowMs: ULong,
): Update {
    val chosen = preferences.alertsInForce()
    for (kind in AlertSound.entries) setAlertSound(kind, kind !in chosen.quietAlerts, nowMs)
    setTollPricesSaid(chosen.tollPricesSaid, nowMs)
    setCameraAlerts(chosen.cameraAlerts, nowMs)
    setRedLightAlerts(chosen.redLightAlerts, nowMs)
    setBumpAlerts(chosen.bumpAlerts, nowMs)
    setCrossingAlerts(chosen.crossingAlerts, nowMs)
    setRoughAlerts(chosen.roughAlerts, nowMs)
    setClosedAlerts(chosen.closedAlerts, nowMs)
    setFloodAlerts(chosen.floodAlerts, nowMs)
    setSignWarning(chosen.warnsOfSigns, nowMs)
    setRoadLimitShown(chosen.roadLimits, chosen.roadLimitEstimates, nowMs)
    setWayBackMode(chosen.wayBack.mode, nowMs)
    setNearbyCameraAlerts(chosen.nearbyCameraAlerts, nowMs)
    setCamerasOnlyOver(chosen.camerasOnlyOver, nowMs)
    setTimedLimits(chosen.timedLimits, nowMs)
    setLowEmissionAlerts(chosen.lowEmissionAlerts, nowMs)
    setSchoolAlerts(chosen.schoolAlerts, nowMs)
    setTollAlerts(chosen.tollAlerts, nowMs)
    setSunGlareAlerts(chosen.sunGlareAlerts, nowMs)
    setLocalNames(chosen.localNames, nowMs)
    setLeavingSaid(chosen.leavingSaid, nowMs)
    // The last one carries the state with every switch in force.
    return setZoneAlerts(chosen.zoneAlerts, nowMs)
}

/** All that [setRoadAlerts] tells the core. */
internal fun Preferences.roadAlertSwitches(): List<Any> =
    listOf(
        cameraAlerts,
        redLightAlerts,
        zoneAlerts,
        bumpAlerts,
        crossingAlerts,
        roughAlerts,
        roadLimits,
        roadLimitEstimates,
        signWarning,
        wayBack,
    ) +
        listOf(nearbyCameraAlerts, timedLimits, lowEmissionAlerts, schoolAlerts, tollAlerts, sunGlareAlerts, localNames) +
        listOf(closedAlerts, floodAlerts, roadAlerts, quietAlerts, tollPricesSaid, camerasOnlyOver, leavingSaid)

/**
 * Whether the roads of a route are of use: for their limits, surface and junctions. What is on the device is
 * read for it. The map service is asked only with [Preferences.onlineLookups] as well.
 * The junction picture alone does not ask: it is drawn from the map, and only gets better with the answer.
 */
internal fun Preferences.wantsRoadData(): Boolean = roadLimits || roughAlerts

/** Whether cameras, lights, bumps and crossings are drawn on the map. They are fetched only with [Preferences.onlineLookups] as well. */
internal fun Preferences.wantsRoadMarks(): Boolean = roadMarks

/** What of the choices decides where cameras, lights, bumps and crossings come from, if at all. */
internal fun Preferences.asksOfRoadside(): List<Any> = listOf(onlineLookups, wantsRoadMarks(), wantsRoadRules(), ownTolls)

/** What the two margins of the speed warning come from. */
internal fun Preferences.speedMargin(): Pair<Int, Int> = speedMarginKph to speedMarginPercent

/** A share of the limit takes the place of the margin in km/h: the core uses the larger of the two. */
internal fun Core.setSpeedMargin(
    chosen: Preferences,
    nowMs: ULong,
): Update {
    val percent = chosen.speedMarginPercent
    val inKph = { setSpeedTolerance((if (percent > 0) 0 else chosen.speedMarginKph).toUByte(), nowMs) }
    val inPercent = { setSpeedTolerancePercent(percent.toUByte(), nowMs) }
    // The one in use goes first: with neither for a moment, the vehicle could be found too fast.
    val (first, second) = if (percent > 0) inPercent() to inKph() else inKph() to inPercent()
    // Either can be the one that finds the vehicle too fast.
    return second.copy(events = first.events + second.events, effects = first.effects + second.effects)
}
