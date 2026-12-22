package app.drawnway

import android.content.Context
import androidx.core.content.edit
import app.drawnway.core.AvoidedStreet
import app.drawnway.core.Point
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal const val MAX_KEPT_AVOIDED = 50

private const val STORE = "avoided_roads"
private const val KEY = "kept"
private const val STREETS_KEY = "streets"
private const val FIELD = '\t'
private const val FIELDS = 3
private const val LINE = '\n'
private const val MAX_NAME = 80
private const val MAX_STORED_CHARS = 16_000

/** A street has at most 50 stretches, each of two numbers. */
private const val MAX_STREETS_CHARS = 40_000
private const val MAX_STRETCHES = 50
private const val MAX_LAT = 90.0
private const val MAX_LNG = 180.0

/** A spot whose road every calculated route stays off. A private place: never logged, never exported. */
data class KeptSpot(
    val point: Point,
    val name: String? = null,
)

/** One spot per line, the name last. */
internal fun encodeAvoided(spots: List<KeptSpot>): String =
    spots.joinToString(LINE.toString()) { spot ->
        listOf(spot.point.lat, spot.point.lng, oneLine(spot.name.orEmpty())).joinToString(FIELD.toString())
    }

/** What [encodeAvoided] wrote, read back. Stored text is not trusted: it is bounded, and a bad line is left out. */
internal fun decodeAvoided(text: String): List<KeptSpot> =
    text
        .take(MAX_STORED_CHARS)
        .lineSequence()
        .mapNotNull(::decodeSpot)
        .distinctBy(KeptSpot::point)
        .take(MAX_KEPT_AVOIDED)
        .toList()

/** One street per line: its name, then the points of its stretches. */
internal fun encodeStreets(streets: List<AvoidedStreet>): String =
    streets.joinToString(LINE.toString()) { street ->
        val points = street.points.flatMap { listOf(it.lat, it.lng) }.map(Double::toString)
        (listOf(oneLine(street.name)) + points).joinToString(FIELD.toString())
    }

/** What [encodeStreets] wrote, read back and bounded as [decodeAvoided] does. */
internal fun decodeStreets(text: String): List<AvoidedStreet> =
    text
        .take(MAX_STREETS_CHARS)
        .lineSequence()
        .mapNotNull(::decodeStreet)
        .take(MAX_AVOIDED_STREETS)
        .toList()

private fun decodeStreet(line: String): AvoidedStreet? {
    val fields = line.split(FIELD)
    val name = fields.first().ifBlank { return null }
    val points = fields.drop(1).chunked(2).mapNotNull { pair -> pointOf(pair.first(), pair.last()) }
    return if (points.isEmpty()) null else AvoidedStreet(name.take(MAX_NAME), points.take(MAX_STRETCHES), emptyList())
}

private fun oneLine(text: String): String = text.replace(LINE, ' ').replace('\r', ' ').replace(FIELD, ' ')

private fun pointOf(
    lat: String,
    lng: String,
): Point? {
    val north = lat.toDoubleOrNull()?.takeIf { it in -MAX_LAT..MAX_LAT }
    val east = lng.toDoubleOrNull()?.takeIf { it in -MAX_LNG..MAX_LNG }
    return if (north != null && east != null) Point(north, east) else null
}

private fun decodeSpot(line: String): KeptSpot? {
    val fields = line.split(FIELD, limit = FIELDS)
    if (fields.size != FIELDS) return null
    val (lat, lng, name) = fields
    return pointOf(lat, lng)?.let { KeptSpot(it, name.take(MAX_NAME).ifBlank { null }) }
}

/** The kept spots with one more, or null when there is no room for it or it is there already. */
internal fun withKept(
    kept: List<KeptSpot>,
    spot: KeptSpot,
): List<KeptSpot>? = if (kept.size < MAX_KEPT_AVOIDED && kept.none { it.point == spot.point }) kept + spot else null

/** The roads always avoided, kept on this device only. Used from the main thread. */
internal class KeptAvoided(
    context: Context,
    private val state: MutableStateFlow<UiState>,
) {
    private val appContext = context.applicationContext
    private val store by lazy { appContext.getSharedPreferences(STORE, Context.MODE_PRIVATE) }

    fun load() {
        val kept = decodeAvoided(store.getString(KEY, null).orEmpty())
        val streets = decodeStreets(store.getString(STREETS_KEY, null).orEmpty())
        state.update { it.copy(keptAvoided = kept, keptStreets = streets) }
    }

    /** Keeps a spot, under the name of a place the app knows there, else of the street. */
    fun keep(
        spot: Point,
        street: String?,
    ) {
        val now = state.value
        val name = placeNameAt(now.places + now.recent, spot) ?: street
        withKept(now.keptAvoided, KeptSpot(spot, name?.let { wholeText(it, MAX_NAME) }))?.let(::write)
    }

    fun forget(spot: Point) = write(state.value.keptAvoided.filter { it.point != spot })

    fun keepStreet(street: AvoidedStreet) {
        // What one route missed is of that route. The next one learns it again if it matters.
        val plain = street.copy(name = wholeText(street.name, MAX_NAME), missed = emptyList())
        withStreet(state.value.keptStreets, plain)?.let(::writeStreets)
    }

    fun forgetStreet(street: AvoidedStreet) = writeStreets(state.value.keptStreets.filterNot(street::isSameAs))

    private fun writeStreets(streets: List<AvoidedStreet>) {
        store.edit { putString(STREETS_KEY, encodeStreets(streets)) }
        state.update { it.copy(keptStreets = streets) }
    }

    private fun write(spots: List<KeptSpot>) {
        store.edit { putString(KEY, encodeAvoided(spots)) }
        state.update { it.copy(keptAvoided = spots) }
    }
}
