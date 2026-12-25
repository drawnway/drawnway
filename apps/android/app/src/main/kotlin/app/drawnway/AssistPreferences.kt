package app.drawnway

private const val KEY_NEARBY_CAMERAS = "nearby_camera_alerts"
private const val KEY_TIMED_LIMITS = "timed_limits"
private const val KEY_LOW_EMISSION = "low_emission_alerts"
private const val KEY_TOLLS = "toll_alerts"
private const val KEY_SUN_GLARE = "sun_glare_alerts"
private const val KEY_LOCAL_NAMES = "local_names"
private const val KEY_LIT_STREETS = "lit_streets"
private const val KEY_KEPT_WARNINGS = "kept_warnings"

internal val ASSIST_KEYS =
    listOf(
        KEY_NEARBY_CAMERAS,
        KEY_TIMED_LIMITS,
        KEY_LOW_EMISSION,
        KEY_TOLLS,
        KEY_SUN_GLARE,
        KEY_LOCAL_NAMES,
        KEY_LIT_STREETS,
        KEY_KEPT_WARNINGS,
    )

internal fun Preferences.assistValues(): Map<String, String> =
    mapOf(
        KEY_NEARBY_CAMERAS to nearbyCameraAlerts.toString(),
        KEY_TIMED_LIMITS to timedLimits.toString(),
        KEY_LOW_EMISSION to lowEmissionAlerts.toString(),
        KEY_TOLLS to tollAlerts.toString(),
        KEY_SUN_GLARE to sunGlareAlerts.toString(),
        KEY_LOCAL_NAMES to localNames.toString(),
        KEY_LIT_STREETS to litStreets.toString(),
        KEY_KEPT_WARNINGS to keptWarnings.toString(),
    )

internal fun Preferences.withAssist(
    values: Map<String, String>,
    kept: Preferences,
): Preferences =
    copy(
        nearbyCameraAlerts = values.switch(KEY_NEARBY_CAMERAS, kept.nearbyCameraAlerts),
        timedLimits = values.switch(KEY_TIMED_LIMITS, kept.timedLimits),
        lowEmissionAlerts = values.switch(KEY_LOW_EMISSION, kept.lowEmissionAlerts),
        tollAlerts = values.switch(KEY_TOLLS, kept.tollAlerts),
        sunGlareAlerts = values.switch(KEY_SUN_GLARE, kept.sunGlareAlerts),
        localNames = values.switch(KEY_LOCAL_NAMES, kept.localNames),
        litStreets = values.switch(KEY_LIT_STREETS, kept.litStreets),
        keptWarnings = values.switch(KEY_KEPT_WARNINGS, kept.keptWarnings),
    )
