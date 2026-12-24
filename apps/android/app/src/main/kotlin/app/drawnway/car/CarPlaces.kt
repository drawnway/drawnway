package app.drawnway.car

import app.drawnway.PlaceMark
import app.drawnway.PlacePin
import app.drawnway.R
import app.drawnway.markedPlaces
import app.drawnway.recentToOffer

/** The destinations to offer in the car, home and work first, each with the label of its kind. */
internal fun carPlaces(
    saved: List<PlacePin>,
    marks: Map<PlaceMark, String>,
    recent: List<PlacePin>,
): List<Pair<Int?, PlacePin>> {
    val marked =
        markedPlaces(saved, marks).map { (mark, place) ->
            val label = if (mark == PlaceMark.Home) R.string.place_home else R.string.place_work
            label to place
        }
    val taken = marked.mapTo(HashSet()) { it.second.id }
    val others = saved.filterNot { it.id in taken }.map { null to it }
    return marked + others + recentToOffer(recent, saved).map { R.string.car_recent to it }
}
