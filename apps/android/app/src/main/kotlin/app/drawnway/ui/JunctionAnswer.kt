package app.drawnway.ui

import app.drawnway.core.Point
import app.drawnway.core.junctionIsHard

/** With no road of the map this near the turn, its tile is not there yet and nothing can be said of it. */
private const val ROAD_AT_TURN_M = 20.0

/** What the roads of the map say of a junction. */
internal sealed interface JunctionAnswer {
    class Hard(
        val picture: JunctionPicture,
    ) : JunctionAnswer

    /** Its roads are known and leave no doubt. Asking again would say the same. */
    data object Plain : JunctionAnswer

    /** The map has no roads there yet. */
    data object Unknown : JunctionAnswer
}

internal fun judge(
    window: RouteWindow,
    roads: List<MapRoad>,
    turn: TurnAhead,
    isHard: (RouteWindow, List<MapRoad>) -> Boolean = { at, around ->
        junctionIsHard(at.line, at.atM, around.map { it.line }, turn.roundabout)
    },
): JunctionAnswer =
    when {
        roads.isEmpty() -> JunctionAnswer.Unknown
        turn.tricky ?: isHard(window, roads) -> JunctionAnswer.Hard(junctionPicture(window, roads))
        roads.any { it.reaches(window.pointAlong(window.atM)) } -> JunctionAnswer.Plain
        else -> JunctionAnswer.Unknown
    }

private fun MapRoad.reaches(point: Point): Boolean =
    line.zipWithNext().any { (from, to) -> metersToStretch(point, from, to) <= ROAD_AT_TURN_M }
