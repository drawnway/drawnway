package app.drawnway

import app.drawnway.core.AvoidedStreet
import app.drawnway.core.CoreException
import app.drawnway.core.FoundPlace
import app.drawnway.core.Point
import app.drawnway.core.StreetStretch
import app.drawnway.core.awayFromWay
import app.drawnway.core.foundStreets
import app.drawnway.core.streetPoints
import app.drawnway.nav.RoadAnswer
import app.drawnway.nav.RoadProblem
import app.drawnway.nav.RoadService

/** The most streets avoided by name, on one route or always. The core takes no more. */
internal const val MAX_AVOIDED_STREETS = 10

/** Looks for streets by name, near the route being planned. */
internal class Streets(
    private val service: RoadService,
) {
    /**
     * The streets that go by [text], the nearest first. Asked around [near] at first: a name many
     * towns have fills the wide answer with those of other towns. Everywhere when it is not there.
     */
    suspend fun find(
        text: String,
        near: Point?,
    ): PlaceSearch {
        val name = text.trim()
        val around = near?.let { read(service.stretches(name, it), name, it) } as? PlaceSearch.Found
        if (around != null && around.places.any { searchKey(name) in searchKey(it.name) }) return around
        return read(service.streets(name, near), name, near)
    }

    private fun read(
        answer: RoadAnswer,
        name: String,
        near: Point?,
    ): PlaceSearch {
        val bytes = answer.bytes ?: return PlaceSearch.Failed(answer.problem ?: RoadProblem.Nothing)
        return try {
            PlaceSearch.Found(foundStreets(bytes.direct(), name, near))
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
    val others = kept.filter { own.none(it::isSameAs) }
    if (others.isEmpty()) return others
    val away = awayFromWay(others.map { it.points }, way)
    return others.filterIndexed { index, _ -> away[index] != null }
}
