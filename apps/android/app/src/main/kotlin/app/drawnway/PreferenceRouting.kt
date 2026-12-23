package app.drawnway

/** What a calculated route is asked for. */
internal fun MutableMap<String, String>.putRouting(chosen: Preferences) =
    with(chosen) {
        put(KEY_ROUTE_CHOICE, routeChoice.name)
        put(KEY_AVOID_HIGHWAYS, avoidHighways.toString())
        put(KEY_AVOID_TOLLS, avoidTolls.toString())
        put(KEY_AVOID_FERRIES, avoidFerries.toString())
        put(KEY_AVOID_UNPAVED, avoidUnpaved.toString())
        put(KEY_UNLIT_COUNTS, unlitCounts.toString())
    }

internal fun Preferences.withRouting(
    values: Map<String, String>,
    kept: Preferences,
) = copy(
    routeChoice = values.choiceOr(KEY_ROUTE_CHOICE, kept.routeChoice),
    avoidHighways = values.switch(KEY_AVOID_HIGHWAYS, kept.avoidHighways),
    avoidTolls = values.switch(KEY_AVOID_TOLLS, kept.avoidTolls),
    avoidFerries = values.switch(KEY_AVOID_FERRIES, kept.avoidFerries),
    avoidUnpaved = values.switch(KEY_AVOID_UNPAVED, kept.avoidUnpaved),
    unlitCounts = values.switch(KEY_UNLIT_COUNTS, kept.unlitCounts),
)
