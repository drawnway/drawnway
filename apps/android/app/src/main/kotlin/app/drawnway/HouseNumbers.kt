package app.drawnway

import android.util.Log
import app.drawnway.core.CoreException
import app.drawnway.core.FoundPlace
import app.drawnway.core.HousePlace
import app.drawnway.core.housePlace
import app.drawnway.core.streetQuery
import app.drawnway.nav.RoadService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

private const val TAG = "HouseNumbers"

/** Somebody waits for the list, and the street alone serves when this takes longer. */
private const val HOUSE_TIMEOUT_S = 8L

/** Finds a house number on a street, for when the place search does not have that house. */
internal class HouseNumbers(
    private val service: RoadService,
    private val compute: CoroutineDispatcher,
) {
    /** The [streets] with the [number] on each. Only the first, the one most likely meant, is asked about. */
    suspend fun on(
        streets: List<FoundPlace>,
        number: String,
    ): List<FoundPlace> {
        val first = streets.firstOrNull() ?: return emptyList()
        return numbered(streets, number, placed(first, number))
    }

    private suspend fun placed(
        street: FoundPlace,
        number: String,
    ): HousePlace? =
        try {
            service.beside(streetQuery(street.name, street.point), HOUSE_TIMEOUT_S, byTap = true).bytes?.let { answer ->
                withContext(compute) { housePlace(answer.direct(), street.name, street.point, number) }
            }
        } catch (e: CoreException) {
            // The class only: the message can hold the street asked about.
            Log.w(TAG, "A street cannot be read (${e.javaClass.simpleName})")
            null
        }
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
