package app.drawnway

import app.drawnway.core.AvoidedStreet
import app.drawnway.core.CoreException
import app.drawnway.core.FoundPlace
import app.drawnway.core.Point
import app.drawnway.core.StreetStretch
import app.drawnway.core.foundStreets
import app.drawnway.core.streetPoints
import app.drawnway.nav.RoadProblem
import app.drawnway.nav.RoadService

/** The most streets avoided by name, on one route or always. The core takes no more. */
internal const val MAX_AVOIDED_STREETS = 10

/** Looks for streets by name, near the route being planned. */
internal class Streets(
    private val service: RoadService,
) {
    suspend fun find(
        text: String,
        near: Point?,
    ): PlaceSearch {
        val answer = service.streets(text.trim(), near)
        val bytes = answer.bytes ?: return PlaceSearch.Failed(answer.problem ?: RoadProblem.Nothing)
        return try {
            PlaceSearch.Found(foundStreets(bytes.direct()).namedFirst(text))
        } catch (_: CoreException) {
            PlaceSearch.Failed(RoadProblem.Nothing)
        }
    }

    /**
     * The street picked, with a point on each of its stretches. When the service gives no
     * list of them, the one found is a start: the names in the route tell what it missed.
     */
    suspend fun whole(street: FoundPlace): AvoidedStreet {
        val bytes = service.stretches(street.name, street.point).bytes
        val points =
            try {
                bytes?.let { streetPoints(it.direct(), street.name, street.point) }.orEmpty()
            } catch (_: CoreException) {
                emptyList()
            }
        return AvoidedStreet(street.name, points.ifEmpty { listOf(street.point) }, emptyList())
    }
}

/** The streets with [text] in their name before the ones the service only takes for close to it. */
internal fun List<FoundPlace>.namedFirst(text: String): List<FoundPlace> {
    val wanted = searchKey(text)
    val (named, others) = partition { wanted in searchKey(it.name) }
    return named + others
}

/** Whether two entries are the same street: one name can be a street in many towns. */
internal fun AvoidedStreet.isSameAs(other: AvoidedStreet): Boolean =
    name == other.name && points.firstOrNull() == other.points.firstOrNull()

/** The streets with one more, or null when there is no room for it or it is there already. */
internal fun withStreet(
    streets: List<AvoidedStreet>,
    street: AvoidedStreet,
): List<AvoidedStreet>? = if (streets.size < MAX_AVOIDED_STREETS && streets.none { it.isSameAs(street) }) streets + street else null

/** The streets, told of the stretches a route still ran along. */
internal fun missing(
    streets: List<AvoidedStreet>,
    along: List<StreetStretch>,
): List<AvoidedStreet> =
    streets.map { street ->
        val missed = along.filter { it.street == street.name }.map { it.at }
        if (missed.isEmpty()) street else street.copy(missed = (street.missed + missed).distinct())
    }

/** The [kept] streets that can be in the way of a route, and are not among its [own]. */
internal fun streetsNear(
    kept: List<AvoidedStreet>,
    own: List<AvoidedStreet>,
    way: List<Point>,
): List<AvoidedStreet> {
    val reachM = corridorOf(way)
    return kept.filter { street -> own.none(street::isSameAs) && street.points.any { nearestOnLine(way, it, reachM) != null } }
}
