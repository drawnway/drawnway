package app.drawnway

private const val KEY_TRIP_COST = "trip_cost_per_km"
private const val KEY_CALENDAR_DRIVES = "calendar_drives"
private const val KEY_OWN_TOLLS = "own_tolls"

internal val TRIP_KEYS = listOf(KEY_TRIP_COST, KEY_CALENDAR_DRIVES, KEY_OWN_TOLLS)

/** The price of a kilometer and of the tolls paid, and whether the calendar offers drives. */
internal fun MutableMap<String, String>.putTrips(chosen: Preferences) {
    chosen.tripCostPerKmMicros?.let { put(KEY_TRIP_COST, it.toString()) }
    put(KEY_CALENDAR_DRIVES, chosen.calendarDrives.toString())
    put(KEY_OWN_TOLLS, chosen.ownTolls.asText())
}

internal fun Preferences.withTrips(
    values: Map<String, String>,
    kept: Preferences,
) = copy(
    // Values from before the price existed say nothing of it, and leave the one typed here.
    tripCostPerKmMicros = values[KEY_TRIP_COST]?.toLongOrNull()?.takeIf { it in COST_PER_KM_MICROS } ?: kept.tripCostPerKmMicros,
    calendarDrives = values.switch(KEY_CALENDAR_DRIVES, kept.calendarDrives),
    ownTolls = values[KEY_OWN_TOLLS]?.let(::ownTollsOf) ?: kept.ownTolls,
)
