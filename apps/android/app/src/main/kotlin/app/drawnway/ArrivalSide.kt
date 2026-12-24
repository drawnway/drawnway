package app.drawnway

import app.drawnway.core.ArrivalSide
import app.drawnway.core.arrivalSide

/** The end of the line is enough to tell the way of arriving. */
private const val END_POINTS = 200

/** The side of the destination of the route driven, when the driver chose one and it can be told. */
internal fun UiState.arrivalSide(): ArrivalSide? {
    val shown = route?.takeIf { it.calculated && !it.reversed } ?: return null
    val destination = planNow()?.destination ?: return null
    return arrivalSide(shown.line.takeLast(END_POINTS), destination.point)
}
