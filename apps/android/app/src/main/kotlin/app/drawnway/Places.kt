package app.drawnway

import android.content.Context
import androidx.core.content.edit
import app.drawnway.core.PlaceReadException
import app.drawnway.core.Point
import app.drawnway.core.readPlace
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale
import java.util.UUID

private const val STORE = "places"
private const val KEY = "saved"
private const val FIELD = '\t'
private const val FIELDS = 4
private const val LINE = '\n'
private const val MAX_PLACES = 200
private const val MAX_PLACE_NAME = 80

/** A place with no address: a point that was typed, pasted, received or pressed on the map. */
data class PlacePin(
    val point: Point,
    val name: String? = null,
    /** Its entry among the saved places. Null for one that is only being looked at. */
    val id: String? = null,
)

/** The saved places as the text they are stored in: one per line, the name last. */
internal fun encodePlaces(places: List<PlacePin>): String =
    places.filter { it.id != null }.joinToString(LINE.toString()) { place ->
        val name =
            place.name
                .orEmpty()
                .replace(LINE, ' ')
                .replace(FIELD, ' ')
        listOf(place.id, place.point.lat, place.point.lng, name).joinToString(FIELD.toString())
    }

/** What [encodePlaces] wrote, read back. A line that is not a place is left out. */
internal fun decodePlaces(text: String): List<PlacePin> =
    text
        .lineSequence()
        .mapNotNull(::decodePlace)
        .take(MAX_PLACES)
        .toList()

private fun decodePlace(line: String): PlacePin? {
    val fields = line.split(FIELD, limit = FIELDS)
    if (fields.size != FIELDS) return null
    val (id, lat, lng, name) = fields
    val point = lat.toDoubleOrNull()?.let { north -> lng.toDoubleOrNull()?.let { east -> Point(north, east) } }
    return point?.takeIf { id.isNotBlank() }?.let { PlacePin(it, name.ifBlank { null }, id) }
}

/** A point as people read it. Five decimals are about a meter. */
internal fun placeText(point: Point): String = String.format(Locale.ROOT, "%.5f, %.5f", point.lat, point.lng)

/** A point as the address other apps on the device open. */
internal fun geoAddress(point: Point): String = String.format(Locale.ROOT, "geo:%.6f,%.6f", point.lat, point.lng)

/** A point as a link anyone can open, and that this app reads back into the same point. */
internal fun placeLink(point: Point): String =
    String.format(Locale.ROOT, "https://www.openstreetmap.org/?mlat=%1$.5f&mlon=%2$.5f#map=16/%1$.5f/%2$.5f", point.lat, point.lng)

/** What goes to another app when a place is shared: its name, where it is, and a link. */
internal fun placeShareText(place: PlacePin): String =
    listOfNotNull(place.name, placeText(place.point), placeLink(place.point)).joinToString(LINE.toString())

/**
 * The place on screen and the places saved. A place is shown when no route is open: a route
 * the driver chose is never pushed aside by a place.
 *
 * Used from the main thread only.
 */
internal class Places(
    context: Context,
    private val state: MutableStateFlow<UiState>,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private val appContext = context.applicationContext
    private val store by lazy { appContext.getSharedPreferences(STORE, Context.MODE_PRIVATE) }

    fun load() {
        val saved = decodePlaces(store.getString(KEY, null).orEmpty())
        state.update { it.copy(places = saved) }
    }

    /** Shows the place a text names. Answers why not, or null when it is on screen. */
    fun show(text: String): PlaceReadException? =
        try {
            pin(readPlace(text, null))
            null
        } catch (refused: PlaceReadException) {
            refused
        }

    fun pin(point: Point) = put(PlacePin(point))

    /** Shows one of the saved places. */
    fun open(id: String) {
        state.value.places
            .firstOrNull { it.id == id }
            ?.let(::put)
    }

    private fun put(place: PlacePin) {
        state.update { if (it.phase == Phase.Idle) it.copy(place = place, problem = null, note = null) else it }
    }

    fun close() {
        state.update { it.copy(place = null) }
    }

    /** Saves the place on screen under a name, or renames it when it is saved already. */
    fun save(name: String) {
        val place = state.value.place ?: return
        val kept = place.copy(name = name.trim().take(MAX_PLACE_NAME).ifBlank { null }, id = place.id ?: newId())
        write((listOf(kept) + state.value.places.filter { it.id != kept.id }).take(MAX_PLACES))
        state.update { it.copy(place = kept) }
    }

    /** Takes a place out of the saved ones. It stays on screen if it is there. */
    fun forget(id: String) {
        write(state.value.places.filter { it.id != id })
        state.update { if (it.place?.id == id) it.copy(place = it.place.copy(id = null)) else it }
    }

    /** Says that a place another app handed over has to wait for the route to be closed. */
    fun waits() {
        state.update { it.copy(note = Note.PlaceWaits) }
    }

    fun unread() {
        state.update { it.copy(problem = Problem.PlaceUnread) }
    }

    private fun write(places: List<PlacePin>) {
        store.edit { putString(KEY, encodePlaces(places)) }
        state.update { it.copy(places = places) }
    }
}
