package app.drawnway

import android.util.Log
import app.drawnway.core.CoreException
import app.drawnway.core.FoundPlace
import app.drawnway.core.HousePlace
import app.drawnway.core.Point
import app.drawnway.core.housePlace
import app.drawnway.core.streetQuery
import app.drawnway.nav.RoadService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "HouseNumbers"

/** For each of the map services: one that is slow today leaves time for the next. */
private const val SERVICE_TIMEOUT_S = 4L

/** Somebody waits for the list, and the street alone serves when this takes longer. */
private const val HOUSE_TIMEOUT_MS = 12_000L

/** Finds a house number on a street, for when the place search does not have that house. */
internal class HouseNumbers(
    private val service: RoadService,
    private val compute: CoroutineDispatcher,
    /** The very house, from the regions kept on the device. Null when none of them has it. */
    private val kept: suspend (street: FoundPlace, number: String) -> Point? = { _, _ -> null },
) {
    /** The [streets] with the [number] on each. Only the first, the one most likely meant, is asked about. */
    suspend fun on(
        streets: List<FoundPlace>,
        number: String,
    ): List<FoundPlace> {
        val first = streets.firstOrNull() ?: return emptyList()
        return numbered(streets, number, kept(first, number)?.let { HousePlace(it, isKnown = true) } ?: placed(first, number))
    }

    private suspend fun placed(
        street: FoundPlace,
        number: String,
    ): HousePlace? =
        try {
            val query = streetQuery(street.name, street.point)
            withTimeoutOrNull(HOUSE_TIMEOUT_MS) { answer(query) }?.let { answer ->
                withContext(compute) { housePlace(answer.direct(), street.name, street.point, number) }
            }
        } catch (e: CoreException) {
            // The class only: the message can hold the street asked about.
            Log.w(TAG, "A street cannot be read (${e.javaClass.simpleName})")
            null
        }

    /** A service that failed a moment ago is asked again only when there is no other. */
    private suspend fun answer(query: String): ByteArray? =
        service.beside(query, SERVICE_TIMEOUT_S).bytes ?: service.beside(query, SERVICE_TIMEOUT_S, byTap = true).bytes
}

/**
 * The [streets] as the addresses typed: each keeps the [number], so that what is picked and saved has it. The first is
 * where it was [placed]. The others stay at a point of their street, and say that they are only about there.
 */
internal fun numbered(
    streets: List<FoundPlace>,
    number: String,
    placed: HousePlace?,
): List<FoundPlace> =
    streets.mapIndexed { index, street ->
        val house = placed.takeIf { index == 0 }
        street.copy(
            name = "${street.name}, $number",
            point = house?.point ?: street.point,
            approximate = house?.isKnown != true,
        )
    }
