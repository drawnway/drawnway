package app.drawnway

import app.drawnway.ui.shortName
import kotlin.math.roundToInt

/**
 * The version of the stored choices. It goes up when a key changes meaning, with a step in
 * [preferencesOf] that reads the old form. A backup made by a newer version is refused.
 */
internal const val SETTINGS_VERSION = 1

internal const val KEY_VERSION = "settings_version"
private const val KEY_LANGUAGE = "language"
private const val KEY_SHAPE = "vehicle_shape"
private const val KEY_COLOR = "vehicle_color"
private const val KEY_DECORATION = "vehicle_decoration"
private const val KEY_UNITS = "units"
private const val KEY_TALK = "talk"
private const val KEY_MUTED = "muted"

/** The keys older versions of the app read as a boolean. */
internal val BOOLEAN_KEYS = setOf(KEY_MUTED)
private const val KEY_OUTPUT = "voice_output"
private const val KEY_PROFILE_NAME = "profile_name"
private const val KEY_VOICE_NAME = "voice_name"
private const val VOICE_NAME_LIMIT = 256
private const val KEY_VOICE_PACK = "voice_pack"
private const val KEY_THEME = "theme"
private const val KEY_ORDER = "route_order"
private const val KEY_SAVE_BATTERY = "save_battery"
private const val KEY_BUILDINGS = "buildings_3d"
private const val KEY_FLAT_MAP = "flat_map"
private const val KEY_CLEAR_COLORS = "clear_colors"
private const val KEY_SPEED_ALERT = "speed_alert_kph"
private const val KEY_SPEED_SOUND = "speed_sound_wanted"
private const val KEY_SPEEDOMETER = "speedometer"
private const val KEY_ROAD_LIMITS = "road_limits"
private const val KEY_ROAD_LIMIT_ESTIMATES = "road_limit_estimates"
private const val KEY_OVER_LOCK = "over_lock_screen"

private const val KEY_FLOATING = "small_window"

/** The first name of it. On was for everybody under this one, chosen or not, so only off says something. */
private const val KEY_FLOATING_BEFORE = "floating_window"
private const val KEY_PHONE_VOICE = "phone_voice"
private const val KEY_HINTS = "hints"
private const val KEY_MUSIC_BUTTONS = "music_buttons"
private const val KEY_HINTS_SEEN = "hints_seen"
private const val KEY_SPEED_MARGIN = "speed_margin_kph"
private const val KEY_SPEED_MARGIN_PERCENT = "speed_margin_percent"
private const val KEY_LIMIT_ONLY_ABOVE = "limit_only_above"
private const val KEY_BREAK_AFTER = "break_after_min"
internal const val KEY_MISSED_TURNS = "missed_turns"
internal const val KEY_LEARN_TRIPS = "learn_trips"

/** Written in place of the minutes when no break is to be suggested. */
private const val NEVER = "off"
private const val KEY_VIBRATE = "vibrate"
private const val KEY_ROAD_MARKS = "road_marks"
private const val KEY_CAMERA_ALERTS = "camera_alerts"
private const val KEY_RED_LIGHT_ALERTS = "red_light_alerts"
private const val KEY_ZONE_ALERTS = "zone_alerts"
private const val KEY_BUMP_ALERTS = "bump_alerts"
private const val KEY_CROSSING_ALERTS = "crossing_alerts"
private const val KEY_ROUGH_ALERTS = "rough_alerts"
private const val KEY_JUNCTION_VIEW = "junction_view"
private const val KEY_ROAD_NAME = "road_name"
private const val KEY_WAY_BACK = "way_back"
private const val KEY_OFFER_PARKING = "offer_parking"
private const val KEY_VOLUME = "voice_volume"
private const val KEY_NORTH_UP = "north_up"
private const val KEY_ZOOM = "map_zoom"
internal const val KEY_ROUTE_CHOICE = "route_style"
internal const val KEY_CURVES = "route_curves"
internal const val KEY_AVOID_HIGHWAYS = "avoid_highways"
internal const val KEY_AVOID_TOLLS = "avoid_tolls"
internal const val KEY_AVOID_FERRIES = "avoid_ferries"
internal const val KEY_AVOID_UNPAVED = "avoid_unpaved"
internal const val KEY_UNLIT_COUNTS = "unlit_counts"
private const val KEY_ONLINE_LOOKUPS = "online_lookups"
private const val KEY_ASK_RECALCULATE = "ask_recalculate"
private const val KEY_PLATE = "plate"
private const val KEY_PLATE_WARNINGS = "plate_warnings"
private const val KEY_RIDDEN = "ridden_vehicle"
private const val KEY_ALERT_POPUPS = "road_alert_popups"

/** Every key a profile is stored under. A key with no value is removed from the store. */
internal val PREFERENCE_KEYS =
    listOf(
        KEY_VERSION,
        KEY_LANGUAGE,
        KEY_SHAPE,
        KEY_COLOR,
        KEY_DECORATION,
        KEY_UNITS,
        KEY_TALK,
        KEY_MUTED,
        KEY_OUTPUT,
        KEY_PROFILE_NAME,
        KEY_VOICE_NAME,
        KEY_VOICE_PACK,
        KEY_THEME,
        KEY_ORDER,
        KEY_SAVE_BATTERY,
        KEY_BUILDINGS,
        KEY_FLAT_MAP,
        KEY_CLEAR_COLORS,
        KEY_SPEED_ALERT,
        KEY_SPEED_SOUND,
        KEY_SPEEDOMETER,
        KEY_ROAD_LIMITS,
        KEY_ROAD_LIMIT_ESTIMATES,
        KEY_OVER_LOCK,
        KEY_FLOATING,
        KEY_FLOATING_BEFORE,
        KEY_PHONE_VOICE,
        KEY_HINTS,
        KEY_MUSIC_BUTTONS,
        KEY_HINTS_SEEN,
        KEY_SPEED_MARGIN,
        KEY_SPEED_MARGIN_PERCENT,
        KEY_LIMIT_ONLY_ABOVE,
        KEY_BREAK_AFTER,
        KEY_MISSED_TURNS,
        KEY_LEARN_TRIPS,
        KEY_VIBRATE,
        KEY_ROAD_MARKS,
        KEY_CAMERA_ALERTS,
        KEY_RED_LIGHT_ALERTS,
        KEY_ZONE_ALERTS,
        KEY_BUMP_ALERTS,
        KEY_CROSSING_ALERTS,
        KEY_ROUGH_ALERTS,
        KEY_JUNCTION_VIEW,
        KEY_ROAD_NAME,
        KEY_REGIONS_WIFI,
        KEY_REGIONS_MAP,
        KEY_REGIONS_UPDATED,
        KEY_WAY_BACK,
        KEY_OFFER_PARKING,
        KEY_VOLUME,
        KEY_NORTH_UP,
        KEY_ZOOM,
        KEY_ROUTE_CHOICE,
        KEY_CURVES,
        KEY_AVOID_HIGHWAYS,
        KEY_AVOID_TOLLS,
        KEY_AVOID_FERRIES,
        KEY_AVOID_UNPAVED,
        KEY_AVOID_LOW_EMISSION,
        KEY_AVOID_FLOODS,
        KEY_UNLIT_COUNTS,
        KEY_LIGHT_CROSSINGS,
        KEY_LIGHT_DETOUR,
        KEY_ONLINE_LOOKUPS,
        KEY_ASK_RECALCULATE,
        KEY_PLATE,
        KEY_PLATE_WARNINGS,
        KEY_RIDDEN,
        KEY_ALERT_POPUPS,
    ) + KEY_ABOARD + LargeVehicle.KEYS + ElectricCar.KEYS + Developer.KEYS + TRIP_KEYS + ASSIST_KEYS + GARAGE_KEYS

/** The speeds a warning can be set to, in km/h. Anything else in a file is not a choice. */
internal val SPEED_ALERT_RANGE = 20..200

/** The profile as text, for the store and for a backup. A choice left to the device has no key. */
internal fun Preferences.toValues(): Map<String, String> =
    buildMap {
        put(KEY_VERSION, SETTINGS_VERSION.toString())
        language?.let { put(KEY_LANGUAGE, it.tag) }
        put(KEY_SHAPE, shape.name)
        put(KEY_COLOR, color.name)
        put(KEY_DECORATION, decoration.name)
        units?.let { put(KEY_UNITS, it.name) }
        put(KEY_TALK, talk.name)
        put(KEY_MUTED, muted.toString())
        put(KEY_OUTPUT, output.name)
        profileName?.let { put(KEY_PROFILE_NAME, it) }
        // Written also when it is the voice of the system, so a backup that says so is told
        // from an older one that knows of no voice.
        put(KEY_VOICE_NAME, voiceName.orEmpty())
        put(KEY_VOICE_PACK, voicePackId.orEmpty())
        put(KEY_THEME, theme.name)
        put(KEY_ORDER, order.name)
        put(KEY_SAVE_BATTERY, saveBattery.toString())
        put(KEY_BUILDINGS, buildings.toString())
        put(KEY_FLAT_MAP, flatMap.toString())
        put(KEY_CLEAR_COLORS, clearColors.toString())
        speedAlertKph?.let { put(KEY_SPEED_ALERT, it.toString()) }
        put(KEY_SPEED_SOUND, speedSound.toString())
        put(KEY_SPEEDOMETER, speedometer.toString())
        put(KEY_ROAD_LIMITS, roadLimits.toString())
        put(KEY_ROAD_LIMIT_ESTIMATES, roadLimitEstimates.toString())
        put(KEY_OVER_LOCK, overLockScreen.toString())
        put(KEY_FLOATING, floatingWindow.toString())
        put(KEY_PHONE_VOICE, phoneVoice.toString())
        put(KEY_HINTS, hints.toString())
        put(KEY_MUSIC_BUTTONS, musicButtons.toString())
        put(KEY_HINTS_SEEN, hintsSeen.stored())
        put(KEY_SPEED_MARGIN, speedMarginKph.toString())
        put(KEY_SPEED_MARGIN_PERCENT, speedMarginPercent.toString())
        put(KEY_LIMIT_ONLY_ABOVE, limitOnlyAbove.toString())
        put(KEY_BREAK_AFTER, breakAfterMin?.toString() ?: NEVER)
        put(KEY_VIBRATE, vibrate.toString())
        put(KEY_ROAD_MARKS, roadMarks.toString())
        put(KEY_CAMERA_ALERTS, cameraAlerts.toString())
        put(KEY_RED_LIGHT_ALERTS, redLightAlerts.toString())
        put(KEY_ZONE_ALERTS, zoneAlerts.toString())
        put(KEY_BUMP_ALERTS, bumpAlerts.toString())
        put(KEY_CROSSING_ALERTS, crossingAlerts.toString())
        put(KEY_ROUGH_ALERTS, roughAlerts.toString())
        put(KEY_JUNCTION_VIEW, junctionView.toString())
        put(KEY_ROAD_NAME, roadName.toString())
        put(KEY_WAY_BACK, wayBack.name)
        put(KEY_OFFER_PARKING, offerParking.toString())
        put(KEY_VOLUME, volume.name)
        put(KEY_NORTH_UP, northUp.toString())
        put(KEY_ZOOM, zoom.name)
        put(KEY_ONLINE_LOOKUPS, onlineLookups.toString())
        put(KEY_ASK_RECALCULATE, askToRecalculate.toString())
        plate?.let { put(KEY_PLATE, it) }
        put(KEY_PLATE_WARNINGS, plateWarnings.toString())
        put(KEY_RIDDEN, ridden.name)
        put(KEY_ALERT_POPUPS, roadAlertPopups.toString())
        putAll(largeVehicle.toValues())
        putAll(developer.toValues())
        putRouting(this@toValues)
        putTrips(this@toValues)
    } + assistValues() + regionValues() + garageValues()

/**
 * Reads a profile from text that may come from a file: a value that is not one of the choices
 * falls back to the default, and the name is cleaned like one typed in the app.
 */
internal fun preferencesOf(
    values: Map<String, String>,
    /** What a choice the values do not mention is left at. */
    kept: Preferences = Preferences(),
): Preferences {
    val defaults = Preferences()
    return Preferences(
        language = values[KEY_LANGUAGE]?.let { tag -> AppLanguage.entries.firstOrNull { it.tag == tag } },
        shape = values.choiceOr(KEY_SHAPE, defaults.shape),
        color = values.choiceOr(KEY_COLOR, defaults.color),
        decoration = values.choiceOr(KEY_DECORATION, kept.decoration),
        units = values.choice<UnitSystem>(KEY_UNITS),
        talk = values.choiceOr(KEY_TALK, defaults.talk),
        muted = values[KEY_MUTED] == "true",
        output = values.choiceOr(KEY_OUTPUT, defaults.output),
        profileName = values[KEY_PROFILE_NAME]?.let(::cleanName)?.let(::shortName),
        // A name that matches no voice of the engine is ignored where it is used.
        voiceName = values.voiceName(KEY_VOICE_NAME, kept.voiceName),
        // An id of a pack this device does not have is ignored where it is used.
        voicePackId = values.voiceName(KEY_VOICE_PACK, kept.voicePackId),
        theme = values.choiceOr(KEY_THEME, defaults.theme),
        order = values.choiceOr(KEY_ORDER, defaults.order),
        saveBattery = values[KEY_SAVE_BATTERY] == "true",
        buildings = values.switch(KEY_BUILDINGS, kept.buildings),
        flatMap = values.switch(KEY_FLAT_MAP, kept.flatMap),
        clearColors = values.switch(KEY_CLEAR_COLORS, kept.clearColors),
        speedAlertKph = values[KEY_SPEED_ALERT]?.toIntOrNull()?.takeIf { it in SPEED_ALERT_RANGE },
        speedSound = values.switch(KEY_SPEED_SOUND, kept.speedSound),
        speedometer = values[KEY_SPEEDOMETER] != "false",
        roadLimits = values.switch(KEY_ROAD_LIMITS, kept.roadLimits),
        roadLimitEstimates = values.switch(KEY_ROAD_LIMIT_ESTIMATES, kept.roadLimitEstimates),
        overLockScreen = values.switch(KEY_OVER_LOCK, kept.overLockScreen),
        floatingWindow = values.switch(KEY_FLOATING, kept.floatingWindow && values[KEY_FLOATING_BEFORE] != "false"),
        hints = values.switch(KEY_HINTS, kept.hints),
        musicButtons = values.switch(KEY_MUSIC_BUTTONS, kept.musicButtons),
        hintsSeen = values[KEY_HINTS_SEEN]?.let(::hintsOf) ?: kept.hintsSeen,
        speedMarginKph = values[KEY_SPEED_MARGIN]?.toIntOrNull()?.takeIf { it in SPEED_MARGINS_KPH } ?: defaults.speedMarginKph,
        speedMarginPercent = values[KEY_SPEED_MARGIN_PERCENT]?.toIntOrNull()?.takeIf { it in SPEED_MARGINS_PERCENT } ?: 0,
        limitOnlyAbove = values.switch(KEY_LIMIT_ONLY_ABOVE, kept.limitOnlyAbove),
        breakAfterMin = breakAfter(values[KEY_BREAK_AFTER], kept.breakAfterMin),
        vibrate = values[KEY_VIBRATE] != "false",
        roadMarks = values.switch(KEY_ROAD_MARKS, kept.roadMarks),
        cameraAlerts = values.switch(KEY_CAMERA_ALERTS, kept.cameraAlerts),
        redLightAlerts = values.switch(KEY_RED_LIGHT_ALERTS, kept.redLightAlerts),
        zoneAlerts = values.switch(KEY_ZONE_ALERTS, kept.zoneAlerts),
        bumpAlerts = values.switch(KEY_BUMP_ALERTS, kept.bumpAlerts),
        crossingAlerts = values.switch(KEY_CROSSING_ALERTS, kept.crossingAlerts),
        roughAlerts = values.roughAlerts(kept),
        junctionView = values.switch(KEY_JUNCTION_VIEW, kept.junctionView),
        roadName = values.switch(KEY_ROAD_NAME, kept.roadName),
        wayBack = wayBackChoiceOf(values[KEY_WAY_BACK], kept.wayBack),
        offerParking = values.switch(KEY_OFFER_PARKING, kept.offerParking),
        volume = values.choiceOr(KEY_VOLUME, defaults.volume),
        northUp = values[KEY_NORTH_UP] == "true",
        zoom = values.choiceOr(KEY_ZOOM, defaults.zoom),
        onlineLookups = values.switch(KEY_ONLINE_LOOKUPS, kept.onlineLookups),
        askToRecalculate = values.switch(KEY_ASK_RECALCULATE, kept.askToRecalculate),
        plate = values.plate(kept.plate),
        plateWarnings = values.switch(KEY_PLATE_WARNINGS, kept.plateWarnings),
        ridden = values.choiceOr(KEY_RIDDEN, kept.ridden),
        largeVehicle = LargeVehicle.of(values, kept.largeVehicle),
        developer = Developer.of(values, kept.developer),
        roadAlertPopups = values.switch(KEY_ALERT_POPUPS, kept.roadAlertPopups),
        phoneVoice = values.switch(KEY_PHONE_VOICE, kept.phoneVoice),
    ).withRouting(values, kept).withTrips(values, kept).withAssist(values, kept).withRegions(values, kept).withGarage(values, kept)
}

/** The version a set of stored values was written by. Values with no version are the first. */
internal fun versionOf(values: Map<String, String>): Int = values[KEY_VERSION]?.toIntOrNull() ?: SETTINGS_VERSION

internal inline fun <reified T : Enum<T>> Map<String, String>.choice(key: String): T? {
    val name = this[key] ?: return null
    return enumValues<T>().firstOrNull { it.name == name }
}

private const val KM_PER_MILE = 1.609344
private const val METRIC_STEP = 10
private const val IMPERIAL_STEP = 5

/** The speed the warning starts at when it is first turned on: 80 km/h, or 50 mph. */
internal const val FIRST_ALERT_KPH = 80

/** The choice stored under a key, or the one given when it holds none of them. */
internal inline fun <reified T : Enum<T>> Map<String, String>.choiceOr(
    key: String,
    fallback: T,
): T = choice<T>(key) ?: fallback

/**
 * The warning speed one step up or down from [kph], in the driver's units: 10 km/h, or 5 mph.
 * It lands on a round number of those units and stays inside what can be chosen.
 */
internal fun steppedAlertKph(
    kph: Int,
    units: UnitSystem,
    up: Boolean,
): Int {
    val direction = if (up) 1 else -1
    val stepped =
        if (units == UnitSystem.Imperial) {
            val mph = (kph / KM_PER_MILE / IMPERIAL_STEP).roundToInt() * IMPERIAL_STEP + direction * IMPERIAL_STEP
            (mph * KM_PER_MILE).roundToInt()
        } else {
            (kph.toDouble() / METRIC_STEP).roundToInt() * METRIC_STEP + direction * METRIC_STEP
        }
    return stepped.coerceIn(SPEED_ALERT_RANGE.first, SPEED_ALERT_RANGE.last)
}

/** A switch as it was stored, or [kept] when the values come from before it existed. */
internal fun Map<String, String>.switch(
    key: String,
    kept: Boolean,
): Boolean = this[key]?.toBooleanStrictOrNull() ?: kept

/** The stored time before a break: one of the choices, never, or the default for anything else. */
internal fun breakAfter(
    stored: String?,
    default: Int?,
): Int? = if (stored == NEVER) null else stored?.toIntOrNull()?.takeIf { it in BREAKS_AFTER_MIN } ?: default

/** The voice picked. Values that say nothing of a voice leave [kept], and an empty name is the voice of the system. */
private fun Map<String, String>.voiceName(
    key: String,
    kept: String?,
): String? {
    val name = this[key] ?: return kept
    return name.takeIf { it.isNotBlank() && it.length <= VOICE_NAME_LIMIT }
}

/** A plate cleaned like one typed in the app. A plate that cleans to nothing leaves the kept one. */
private fun Map<String, String>.plate(kept: String?): String? = this[KEY_PLATE]?.let(::cleanPlate) ?: kept

/**
 * The rough surface warning asks the map service about the roads, as the limit sign does. Values
 * from before the warning existed have no choice for it: there, a sign turned off keeps the
 * service unasked.
 */
private fun Map<String, String>.roughAlerts(kept: Preferences): Boolean =
    switch(KEY_ROUGH_ALERTS, kept.roughAlerts && switch(KEY_ROAD_LIMITS, true))
