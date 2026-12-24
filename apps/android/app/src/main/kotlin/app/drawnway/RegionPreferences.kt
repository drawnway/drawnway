package app.drawnway

internal const val KEY_REGIONS_WIFI = "regions_on_wifi"
internal const val KEY_REGIONS_MAP = "regions_with_map"

/** What is kept of how the regions are downloaded and used. */
internal fun Preferences.regionValues(): Map<String, String> =
    mapOf(KEY_REGIONS_WIFI to regionsOnWifi.toString(), KEY_REGIONS_MAP to regionsWithMap.toString())

internal fun Preferences.withRegions(
    values: Map<String, String>,
    kept: Preferences,
): Preferences =
    copy(
        regionsOnWifi = values.switch(KEY_REGIONS_WIFI, kept.regionsOnWifi),
        regionsWithMap = values.switch(KEY_REGIONS_MAP, kept.regionsWithMap),
    )
