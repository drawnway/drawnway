package app.drawnway

import android.content.Context
import androidx.core.content.edit
import app.drawnway.core.Point
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal const val MAX_KEPT_AVOIDED = 50

private const val STORE = "avoided_roads"
private const val KEY = "kept"
private const val FIELD = '\t'
private const val FIELDS = 3
private const val LINE = '\n'
private const val MAX_NAME = 80
private const val MAX_STORED_CHARS = 16_000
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
        val name =
            spot.name
                .orEmpty()
                .replace(LINE, ' ')
                .replace('\r', ' ')
                .replace(FIELD, ' ')
        listOf(spot.point.lat, spot.point.lng, name).joinToString(FIELD.toString())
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

private fun decodeSpot(line: String): KeptSpot? {
    val fields = line.split(FIELD, limit = FIELDS)
    if (fields.size != FIELDS) return null
    val (lat, lng, name) = fields
    val north = lat.toDoubleOrNull()?.takeIf { it in -MAX_LAT..MAX_LAT }
    val east = lng.toDoubleOrNull()?.takeIf { it in -MAX_LNG..MAX_LNG }
    return if (north != null && east != null) KeptSpot(Point(north, east), name.take(MAX_NAME).ifBlank { null }) else null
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
        state.update { it.copy(keptAvoided = kept) }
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

    private fun write(spots: List<KeptSpot>) {
        store.edit { putString(KEY, encodeAvoided(spots)) }
        state.update { it.copy(keptAvoided = spots) }
    }
}
