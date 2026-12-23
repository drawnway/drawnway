package app.drawnway

import android.util.Log
import app.drawnway.core.CoreException
import app.drawnway.core.FoundPlace
import app.drawnway.core.Point
import app.drawnway.core.RefusedPlace
import app.drawnway.core.streetNumberPlace
import app.drawnway.core.streetNumbers
import app.drawnway.core.streetPart
import app.drawnway.core.streetQuery
import app.drawnway.nav.RoadService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

private const val TAG = "RefusedStreets"

/** What the screens of the list ask about streets. All of it needs the network. */
internal interface RefusedStreets {
    suspend fun find(text: String): PlaceSearch

    /** A point on each known stretch. With no network, the point it was found at. */
    suspend fun whole(street: FoundPlace): List<Point>

    /** The line and house numbers of a street, to take a part of it. */
    suspend fun map(street: FoundPlace): StreetLookup
}

/** One street as the map knows it. */
internal interface StreetPlaces {
    /** The lowest and highest house number, or null when too few are known to ask for one. */
    val numbers: UIntRange?

    suspend fun at(number: UInt): Point?

    /** Null when the two points are not on this street. */
    suspend fun part(
        from: Point,
        to: Point,
        oneWay: Boolean,
    ): RefusedPlace.Street?
}

internal sealed interface StreetLookup {
    data class Found(
        val street: StreetPlaces,
    ) : StreetLookup

    data object Unreachable : StreetLookup

    data object NotMapped : StreetLookup
}

internal class NativeRefusedStreets(
    private val service: RoadService,
    /** Where to look first: the part of the world the map showed last. */
    private val near: () -> Point?,
    private val compute: CoroutineDispatcher,
) : RefusedStreets {
    private val streets = Streets(service)

    override suspend fun find(text: String): PlaceSearch = streets.find(text, near())

    override suspend fun whole(street: FoundPlace): List<Point> = streets.whole(street).points

    override suspend fun map(street: FoundPlace): StreetLookup =
        try {
            val query = streetQuery(street.name, street.point)
            val answer = service.beside(query).bytes
            if (answer == null) {
                StreetLookup.Unreachable
            } else {
                val known = withContext(compute) { streetNumbers(answer.direct(), street.name, street.point) }
                if (known == null) {
                    StreetLookup.NotMapped
                } else {
                    val range =
                        known.numbers
                            .takeIf { known.enough && it.isNotEmpty() }
                            ?.let { it.first().number..it.last().number }
                    StreetLookup.Found(NativeStreetPlaces(answer, street, range))
                }
            }
        } catch (e: CoreException) {
            // The class only: the message can hold the street asked about.
            Log.w(TAG, "A street cannot be read (${e.javaClass.simpleName})")
            StreetLookup.NotMapped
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
        ): RefusedPlace.Street? = read { streetPart(answer.direct(), street.name, street.point, from, to, oneWay) as? RefusedPlace.Street }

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
