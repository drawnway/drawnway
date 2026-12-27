package app.drawnway

import app.drawnway.core.RoadChoice
import app.drawnway.core.tellingNames

/** The road each route offered is told by. They came from more than one answer, so they are told apart here. */
internal fun RoadPlan.roadNames(): List<String?> {
    val names = tellingNames(choices.map { it.mainRoads })
    return choices.mapIndexed { index, choice -> names.getOrNull(index) ?: choice.via }
}

/** The name [choice] has among the routes offered. */
internal fun RoadPlan.nameOf(choice: RoadChoice): String? = roadNames().getOrNull(choices.indexOfFirst { it === choice }) ?: choice.via
