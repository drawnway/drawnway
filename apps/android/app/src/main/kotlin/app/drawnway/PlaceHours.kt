package app.drawnway

import android.util.Log
import app.drawnway.core.CoreException
import app.drawnway.core.OpenState
import app.drawnway.core.Opening
import app.drawnway.core.openingAt
import app.drawnway.core.placeHours
import app.drawnway.core.placeHoursQuery
import app.drawnway.nav.RoadService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.time.ZoneId

private const val TAG = "Drawnway"
private const val MILLIS = 1_000.0

/** One place is a small question, and the driver is about to leave. */
private const val ONE_PLACE_TIMEOUT_S = 12L

/** The hours of [place], as the map writes them. */
data class PlaceHours(
    val place: PlacePin,
    val text: String,
)

/** The place whose hours matter now: the one looked at, else where the routes on offer go. Not while driving. */
private fun UiState.placeWithHours(): PlacePin? = (place ?: planNow()?.destination)?.takeIf { phase != Phase.Driving && it.name != null }

/** The hours known of [of]. Never those of the place before. */
internal fun UiState.hoursOf(of: PlacePin?): String? = placeHours?.takeIf { it.place.point == of?.point && it.place.name == of.name }?.text

/** The hours of the place the road route ends at, also for one opened again from the library. */
internal fun UiState.hoursAtTheEnd(): String? = planNow()?.destination?.let(::hoursOf)

/** Asks for the hours of each place looked at, where the driver allows lookups. */
internal suspend fun followPlaceHours(
    state: MutableStateFlow<UiState>,
    ask: suspend (PlacePin) -> String?,
) {
    state.map { it.placeWithHours() }.distinctUntilChanged().collectLatest { place ->
        val now = state.value
        if (place == null || !now.preferences.onlineLookups || now.hoursOf(place) != null) return@collectLatest
        val text = ask(place) ?: return@collectLatest
        state.update { it.copy(placeHours = PlaceHours(place, text)) }
    }
}

internal fun hoursAsker(
    service: RoadService,
    compute: CoroutineDispatcher,
): suspend (PlacePin) -> String? =
    { place ->
        try {
            val answer = service.beside(placeHoursQuery(place.point), ONE_PLACE_TIMEOUT_S).bytes
            withContext(compute) { answer?.let { placeHours(it.direct(), place.point, place.name.orEmpty()) } }
        } catch (e: CoreException) {
            // The place is there all the same, only its hours are not told.
            Log.i(TAG, "The hours of a place cannot be read (${e.javaClass.simpleName})")
            null
        }
    }

internal typealias ReadHours = (String, LocalWeekTime) -> Opening

internal val nativeOpening: ReadHours = { text, at -> openingAt(text, at.weekday, at.minute) }

/** What [hours] say of [seconds] from now. */
internal fun openingIn(
    hours: String,
    seconds: Double,
    nowMs: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault(),
    read: ReadHours = nativeOpening,
): Opening = read(hours, localWeekTime(nowMs + (seconds * MILLIS).toLong(), zone))

/** Whether the driver would find a closed door. Hours that are not understood warn of nothing. */
internal fun closedOnArrival(
    hours: String?,
    driveSeconds: Double,
    nowMs: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault(),
    read: ReadHours = nativeOpening,
): Boolean = hours != null && driveSeconds > 0.0 && openingIn(hours, driveSeconds, nowMs, zone, read).state == OpenState.CLOSED
