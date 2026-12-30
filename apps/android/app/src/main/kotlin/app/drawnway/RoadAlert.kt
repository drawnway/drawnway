package app.drawnway

import androidx.annotation.StringRes
import app.drawnway.core.AlertSound

/** A kind of road alert the driver turns on and off, with a sound of its own. */
internal enum class RoadAlert(
    @param:StringRes val label: Int,
    val sound: AlertSound,
    /** Few people change it, so it is not among the first ones. */
    val advanced: Boolean,
    val wanted: (Preferences) -> Boolean,
    val set: (Preferences, Boolean) -> Preferences,
) {
    Cameras(R.string.camera_alerts, AlertSound.CAMERAS, false, { it.cameraAlerts }, { all, on -> all.copy(cameraAlerts = on) }),
    RedLights(R.string.red_light_alerts, AlertSound.RED_LIGHTS, false, { it.redLightAlerts }, { all, on -> all.copy(redLightAlerts = on) }),
    Bumps(R.string.bump_alerts, AlertSound.SPEED_BUMPS, false, { it.bumpAlerts }, { all, on -> all.copy(bumpAlerts = on) }),
    Schools(R.string.school_alerts, AlertSound.SCHOOL_ZONES, false, { it.schoolAlerts }, { all, on -> all.copy(schoolAlerts = on) }),
    Tolls(R.string.toll_alerts, AlertSound.TOLLS, false, { it.tollAlerts }, { all, on -> all.copy(tollAlerts = on) }),
    Closed(R.string.closed_alerts, AlertSound.CLOSED_ROADS, false, { it.closedAlerts }, { all, on -> all.copy(closedAlerts = on) }),
    Floods(R.string.flood_alerts, AlertSound.FLOODS, false, { it.floodAlerts }, { all, on -> all.copy(floodAlerts = on) }),
    Zones(R.string.zone_alerts, AlertSound.AVERAGE_ZONES, true, { it.zoneAlerts }, { all, on -> all.copy(zoneAlerts = on) }),
    Crossings(
        R.string.crossing_alerts,
        AlertSound.LEVEL_CROSSINGS,
        true,
        { it.crossingAlerts },
        { all, on -> all.copy(crossingAlerts = on) },
    ),
    Rough(R.string.rough_alerts, AlertSound.ROUGH_ROADS, true, { it.roughAlerts }, { all, on -> all.copy(roughAlerts = on) }),
    LowEmission(
        R.string.low_emission_alerts,
        AlertSound.LOW_EMISSION_ZONES,
        true,
        { it.lowEmissionAlerts },
        { all, on -> all.copy(lowEmissionAlerts = on) },
    ),
    SunGlare(R.string.sun_glare_alerts, AlertSound.SUN_GLARE, true, { it.sunGlareAlerts }, { all, on -> all.copy(sunGlareAlerts = on) }),
}

/** With [kind] said, or only shown. */
internal fun Preferences.withSound(
    kind: AlertSound,
    said: Boolean,
): Preferences = copy(quietAlerts = if (said) quietAlerts - kind else quietAlerts + kind)

/** The choices as the core takes them: with the one switch for all of them off, no kind is wanted. */
internal fun Preferences.alertsInForce(): Preferences =
    if (roadAlerts) this else RoadAlert.entries.fold(this) { all, alert -> alert.set(all, false) }
