package app.drawnway

import android.util.Log
import app.drawnway.core.CoreException
import app.drawnway.core.FoundPlace
import app.drawnway.core.Point
import app.drawnway.core.RefusedPlace
import app.drawnway.core.RouteOptions
import app.drawnway.core.RouteStyle
import app.drawnway.core.VehicleKind
import app.drawnway.core.roadLegWaysRequest
import app.drawnway.core.roadPart
import app.drawnway.core.streetNumberPlace
import app.drawnway.core.streetNumbers
import app.drawnway.core.streetPart
import app.drawnway.core.streetQuery
import app.drawnway.nav.RoadAnswer
import app.drawnway.nav.RoadProblem
import app.drawnway.nav.RoadService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

private const val TAG = "RefusedStreets"

/** What the screens of the list ask about streets. All of it needs the network. */
internal interface RefusedStreets {
    suspend fun find(text: String): PlaceSearch

    /** A point on each known stretch. With no network, the point it was found at. */
    suspend fun whole(street: FoundPlace): List<Point>

    /**
     * The line and house numbers of a street, to take a part of it. Where the map service does not
     * answer or does not know the street, its parts come from [road] and it has no numbers.
     */
    suspend fun map(street: FoundPlace): StreetPlaces

    /** Any road, its part found from the two points alone. */
    val road: StreetPlaces
}

/** The part of a street between two points. */
internal sealed interface StreetPart {
    data class Found(
        val place: RefusedPlace.Street,
    ) : StreetPart

    /** The two points are not on this street, or no one road goes from one to the other. */
    data object NotOneStreet : StreetPart

    /** Nobody could be asked: with no network, only a region kept on the phone answers. */
    data object Unreachable : StreetPart
}

/** One street as the map knows it. */
internal interface StreetPlaces {
    /** The lowest and highest house number, or null when too few are known to ask for one. */
    val numbers: UIntRange?

    suspend fun at(number: UInt): Point?

    suspend fun part(
        from: Point,
        to: Point,
        oneWay: Boolean,
    ): StreetPart
}

/** Somebody is looking at the screen, and the way by road serves when this takes longer. */
private const val STREET_TIMEOUT_S = 10L

/** The plain way from one point to the other, whatever the driver likes: it is a line on the map, not a trip. */
private val DIRECT =
    RouteOptions(style = RouteStyle.SHORTEST, avoidHighways = false, avoidTolls = false, vehicleKind = VehicleKind.CAR)

internal class NativeRefusedStreets(
    private val service: RoadService,
    /** Where to look first: the part of the world the map showed last. */
    private val near: () -> Point?,
    private val compute: CoroutineDispatcher,
) : RefusedStreets {
    private val streets = Streets(service)

    override suspend fun find(text: String): PlaceSearch = streets.find(text, near())

    override suspend fun whole(street: FoundPlace): List<Point> = streets.whole(street).points

    override val road: StreetPlaces = RoadBetween(service, compute)

    override suspend fun map(street: FoundPlace): StreetPlaces =
        try {
            val answer = service.beside(streetQuery(street.name, street.point), STREET_TIMEOUT_S).bytes
            val known = answer?.let { withContext(compute) { streetNumbers(it.direct(), street.name, street.point) } }
            if (answer == null || known == null) {
                road
            } else {
                val range =
                    known.numbers
                        .takeIf { known.enough && it.isNotEmpty() }
                        ?.let { it.first().number..it.last().number }
                NativeStreetPlaces(answer, street, range)
            }
        } catch (e: CoreException) {
            // The class only: the message can hold the street asked about.
            Log.w(TAG, "A street cannot be read (${e.javaClass.simpleName})")
            road
        }

    private inner class NativeStreetPlaces(
        private val answer: ByteArray,
        private val street: FoundPlace,
        override val numbers: UIntRange?,
    ) : StreetPlaces {
        override suspend fun at(number: UInt): Point? = read { streetNumberPlace(answer.direct(), street.name, street.point, number) }

        override suspend fun part(
            from: Point,
            to: Point,
            oneWay: Boolean,
        ): StreetPart = read { streetPart(answer.direct(), street.name, street.point, from, to, oneWay) }.asPart()

        private suspend fun <T> read(call: () -> T?): T? =
            withContext(compute) {
                try {
                    call()
                } catch (e: CoreException) {
                    Log.w(TAG, "A part of a street cannot be read (${e.javaClass.simpleName})")
                    null
                }
            }
    }
}

private fun RefusedPlace?.asPart(): StreetPart = (this as? RefusedPlace.Street)?.let(StreetPart::Found) ?: StreetPart.NotOneStreet

/** A part of any road: the way by road from one point to the other, asked for in both directions. */
private class RoadBetween(
    private val service: RoadService,
    private val compute: CoroutineDispatcher,
) : StreetPlaces {
    override val numbers: UIntRange? = null

    override suspend fun at(number: UInt): Point? = null

    override suspend fun part(
        from: Point,
        to: Point,
        oneWay: Boolean,
    ): StreetPart =
        try {
            val there = way(from, to)
            // Against a street of one direction only the way back follows it.
            val back = if (oneWay) null else way(to, from)
            val nobody = there.nobodyAnswered && back?.nobodyAnswered != false
            if (nobody) StreetPart.Unreachable else withContext(compute) { roadPart(there.bytes, back?.bytes, from, to, oneWay) }.asPart()
        } catch (e: CoreException) {
            Log.w(TAG, "A part of a road cannot be read (${e.javaClass.simpleName})")
            StreetPart.NotOneStreet
        }

    private suspend fun way(
        from: Point,
        to: Point,
    ): RoadAnswer = service.route(roadLegWaysRequest(from, to, DIRECT, avoided = emptyList(), streets = emptyList()))
}

private val RoadAnswer.nobodyAnswered: Boolean
    get() = problem == RoadProblem.Unreachable || problem == RoadProblem.Refused || problem == RoadProblem.NoRegion
