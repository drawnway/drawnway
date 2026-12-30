package app.drawnway

internal const val KEY_ABOARD = "aboard"
internal const val KEY_AVOID_LOW_EMISSION = "avoid_low_emission"
internal const val KEY_AVOID_FLOODS = "avoid_floods"
internal const val KEY_LIGHT_CROSSINGS = "light_crossings"
internal const val KEY_LIGHT_DETOUR = "light_detour"

/** What a calculated route is asked for, and whether missed turns are told of earlier. */
internal fun MutableMap<String, String>.putRouting(chosen: Preferences) =
    with(chosen) {
        put(KEY_ROUTE_CHOICE, routeChoice.name)
        put(KEY_CURVES, curveStrength.name)
        put(KEY_AVOID_HIGHWAYS, avoidHighways.toString())
        put(KEY_AVOID_TOLLS, avoidTolls.toString())
        put(KEY_AVOID_FERRIES, avoidFerries.toString())
        put(KEY_AVOID_UNPAVED, avoidUnpaved.toString())
        put(KEY_AVOID_LOW_EMISSION, avoidLowEmission.toString())
        put(KEY_AVOID_FLOODS, avoidFloods.toString())
        put(KEY_ABOARD, aboard.name)
        putAll(electricCar.toValues())
        put(KEY_UNLIT_COUNTS, unlitCounts.toString())
        put(KEY_LIGHT_CROSSINGS, lightCrossings.toString())
        put(KEY_LIGHT_DETOUR, lightDetour.name)
        put(KEY_MISSED_TURNS, missedTurns.toString())
        put(KEY_LEARN_TRIPS, learnTrips.toString())
    }

internal fun Preferences.withRouting(
    values: Map<String, String>,
    kept: Preferences,
) = copy(
    routeChoice = values.choiceOr(KEY_ROUTE_CHOICE, kept.routeChoice),
    curveStrength = values.choiceOr(KEY_CURVES, kept.curveStrength),
    avoidHighways = values.switch(KEY_AVOID_HIGHWAYS, kept.avoidHighways),
    avoidTolls = values.switch(KEY_AVOID_TOLLS, kept.avoidTolls),
    avoidFerries = values.switch(KEY_AVOID_FERRIES, kept.avoidFerries),
    avoidUnpaved = values.switch(KEY_AVOID_UNPAVED, kept.avoidUnpaved),
    avoidLowEmission = values.switch(KEY_AVOID_LOW_EMISSION, kept.avoidLowEmission),
    avoidFloods = values.switch(KEY_AVOID_FLOODS, kept.avoidFloods),
    aboard = values.choiceOr(KEY_ABOARD, kept.aboard),
    electricCar = ElectricCar.of(values, kept.electricCar),
    unlitCounts = values.switch(KEY_UNLIT_COUNTS, kept.unlitCounts),
    lightCrossings = values.switch(KEY_LIGHT_CROSSINGS, kept.lightCrossings),
    lightDetour = values.choiceOr(KEY_LIGHT_DETOUR, kept.lightDetour),
    missedTurns = values.switch(KEY_MISSED_TURNS, kept.missedTurns),
    learnTrips = values.switch(KEY_LEARN_TRIPS, kept.learnTrips),
)
