package app.drawnway

import app.drawnway.core.AlertSound
import app.drawnway.core.ChoiceReason

private const val KEY_NEARBY_CAMERAS = "nearby_camera_alerts"
private const val KEY_CAMERAS_ONLY_OVER = "cameras_only_over"
private const val KEY_TIMED_LIMITS = "timed_limits"
private const val KEY_SIGN_WARNING = "sign_warning"
private const val KEY_LOW_EMISSION = "low_emission_alerts"
private const val KEY_SCHOOLS = "school_alerts"
private const val KEY_TOLLS = "toll_alerts"
private const val KEY_SUN_GLARE = "sun_glare_alerts"
private const val KEY_MY_ALERTS = "my_alerts"
private const val KEY_LOCAL_NAMES = "local_names"
private const val KEY_LIT_STREETS = "lit_streets"
private const val KEY_PREFER_LIT = "prefer_lit"
private const val KEY_KEPT_WARNINGS = "kept_warnings"
private const val KEY_ROAD_ALERTS = "road_alerts"
private const val KEY_QUIET_ALERTS = "quiet_alerts"
private const val KEY_TOLL_PRICES_SAID = "toll_prices_said"
private const val KEY_CLOSED_ALERTS = "closed_alerts"
private const val KEY_FLOOD_ALERTS = "flood_alerts"
private const val KEY_LEAVING_SAID = "leaving_said"
private const val KEY_WEATHER_AHEAD = "weather_ahead_alerts"
private const val KEY_USUAL_FIRST = "usual_first"
private const val KEY_TAKEN_FOR = "taken_for"

internal val ASSIST_KEYS =
    listOf(
        KEY_NEARBY_CAMERAS,
        KEY_CAMERAS_ONLY_OVER,
        KEY_TIMED_LIMITS,
        KEY_SIGN_WARNING,
        KEY_LOW_EMISSION,
        KEY_SCHOOLS,
        KEY_TOLLS,
        KEY_SUN_GLARE,
        KEY_MY_ALERTS,
        KEY_LOCAL_NAMES,
        KEY_LIT_STREETS,
        KEY_PREFER_LIT,
        KEY_KEPT_WARNINGS,
        KEY_ROAD_ALERTS,
        KEY_QUIET_ALERTS,
        KEY_TOLL_PRICES_SAID,
        KEY_CLOSED_ALERTS,
        KEY_FLOOD_ALERTS,
        KEY_LEAVING_SAID,
        KEY_WEATHER_AHEAD,
        KEY_USUAL_FIRST,
        KEY_TAKEN_FOR,
    )

internal fun Preferences.assistValues(): Map<String, String> =
    mapOf(
        KEY_NEARBY_CAMERAS to nearbyCameraAlerts.toString(),
        KEY_CAMERAS_ONLY_OVER to camerasOnlyOver.toString(),
        KEY_TIMED_LIMITS to timedLimits.toString(),
        KEY_SIGN_WARNING to signWarning.toString(),
        KEY_LOW_EMISSION to lowEmissionAlerts.toString(),
        KEY_SCHOOLS to schoolAlerts.toString(),
        KEY_TOLLS to tollAlerts.toString(),
        KEY_SUN_GLARE to sunGlareAlerts.toString(),
        KEY_MY_ALERTS to myAlerts.toString(),
        KEY_LOCAL_NAMES to localNames.toString(),
        KEY_LIT_STREETS to litStreets.toString(),
        KEY_PREFER_LIT to preferLit.toString(),
        KEY_KEPT_WARNINGS to keptWarnings.toString(),
        KEY_ROAD_ALERTS to roadAlerts.toString(),
        KEY_QUIET_ALERTS to quietAlerts.joinToString(",") { it.name },
        KEY_TOLL_PRICES_SAID to tollPricesSaid.toString(),
        KEY_CLOSED_ALERTS to closedAlerts.toString(),
        KEY_FLOOD_ALERTS to floodAlerts.toString(),
        KEY_LEAVING_SAID to leavingSaid.toString(),
        KEY_WEATHER_AHEAD to weatherAhead.toString(),
        KEY_USUAL_FIRST to usualFirst.toString(),
        KEY_TAKEN_FOR to takenFor.joinToString(",") { it.name },
    )

internal fun Preferences.withAssist(
    values: Map<String, String>,
    kept: Preferences,
): Preferences =
    copy(
        nearbyCameraAlerts = values.switch(KEY_NEARBY_CAMERAS, kept.nearbyCameraAlerts),
        camerasOnlyOver = values.switch(KEY_CAMERAS_ONLY_OVER, kept.camerasOnlyOver),
        timedLimits = values.switch(KEY_TIMED_LIMITS, kept.timedLimits),
        signWarning = values.switch(KEY_SIGN_WARNING, kept.signWarning),
        lowEmissionAlerts = values.switch(KEY_LOW_EMISSION, kept.lowEmissionAlerts),
        schoolAlerts = values.switch(KEY_SCHOOLS, kept.schoolAlerts),
        tollAlerts = values.switch(KEY_TOLLS, kept.tollAlerts),
        sunGlareAlerts = values.switch(KEY_SUN_GLARE, kept.sunGlareAlerts),
        myAlerts = values.switch(KEY_MY_ALERTS, kept.myAlerts),
        localNames = values.switch(KEY_LOCAL_NAMES, kept.localNames),
        litStreets = values.switch(KEY_LIT_STREETS, kept.litStreets),
        preferLit = values.switch(KEY_PREFER_LIT, kept.preferLit),
        keptWarnings = values.switch(KEY_KEPT_WARNINGS, kept.keptWarnings),
        roadAlerts = values.switch(KEY_ROAD_ALERTS, kept.roadAlerts),
        quietAlerts = values[KEY_QUIET_ALERTS]?.let(::quietAlertsOf) ?: kept.quietAlerts,
        tollPricesSaid = values.switch(KEY_TOLL_PRICES_SAID, kept.tollPricesSaid),
        closedAlerts = values.switch(KEY_CLOSED_ALERTS, kept.closedAlerts),
        floodAlerts = values.switch(KEY_FLOOD_ALERTS, kept.floodAlerts),
        leavingSaid = values.switch(KEY_LEAVING_SAID, kept.leavingSaid),
        weatherAhead = values.switch(KEY_WEATHER_AHEAD, kept.weatherAhead),
        usualFirst = values.switch(KEY_USUAL_FIRST, kept.usualFirst),
        takenFor = values[KEY_TAKEN_FOR]?.let(::takenForOf) ?: kept.takenFor,
    )

/** The kinds written in [names]. One this version does not know is left out. */
private fun quietAlertsOf(names: String): Set<AlertSound> =
    names.split(',').mapNotNullTo(mutableSetOf()) { name -> AlertSound.entries.firstOrNull { it.name == name } }

/** The reasons written in [names]. One this version does not know is left out. */
private fun takenForOf(names: String): List<ChoiceReason> =
    names.split(',').mapNotNull { name -> ChoiceReason.entries.firstOrNull { it.name == name } }
