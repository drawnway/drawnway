package app.drawnway

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import app.drawnway.core.AvoidedStreet
import app.drawnway.core.Point
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedException
import app.drawnway.core.RefusedPlace
import app.drawnway.core.readRefused
import app.drawnway.core.refusedFromOld
import app.drawnway.core.writeRefused
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal const val MAX_KEPT_AVOIDED = 50

private const val TAG = "KeptAvoided"
private const val STORE = "avoided_roads"

/** The list, in the form of the core. */
internal const val LIST_KEY = "refused"

/** A list the core could not read, put aside so that a new one does not take its place. */
internal const val DAMAGED_KEY = "refused_damaged"

/** What was kept before there was one list. Read once, and left alone when that fails. */
internal const val OLD_SPOTS_KEY = "kept"
internal const val OLD_STREETS_KEY = "streets"

private const val MAX_NAME = 80

/** A spot whose road every calculated route stays off. A private place: never logged, never exported. */
data class KeptSpot(
    val point: Point,
    val name: String? = null,
)

/** The texts of this device the list is kept in. */
internal interface KeptTexts {
    fun read(key: String): String?

    /** Writes all of [texts] at once, or none. Null removes a text. */
    fun write(texts: Map<String, String?>)
}

private class KeptPreferences(
    context: Context,
) : KeptTexts {
    private val appContext = context.applicationContext
    private val store: SharedPreferences by lazy { appContext.getSharedPreferences(STORE, Context.MODE_PRIVATE) }

    override fun read(key: String): String? = store.getString(key, null)

    override fun write(texts: Map<String, String?>) = store.edit { texts.forEach { (key, text) -> putString(key, text) } }
}

/**
 * A list as it is kept and as it is read. Android adds spaces to a kept text that ends with a line
 * break, and the core rightly takes no such line, so the break goes and what was added with it.
 */
internal fun String.withoutEndBreak(): String = trimEnd(' ', '\n')

/** What the core does with the list. Each call throws a [RefusedException] for one it does not take. */
internal interface RefusedCore {
    fun read(kept: String): List<RefusedEntry>

    fun write(entries: List<RefusedEntry>): String

    fun fromOld(
        spots: String,
        streets: String,
    ): List<RefusedEntry>
}

private object NativeRefusedCore : RefusedCore {
    override fun read(kept: String): List<RefusedEntry> = told { readRefused(kept.encodeToByteArray().direct()) }

    override fun write(entries: List<RefusedEntry>): String = told { writeRefused(entries).decodeToString() }

    override fun fromOld(
        spots: String,
        streets: String,
    ): List<RefusedEntry> = told { refusedFromOld(spots, streets) }

    /** Logs why the core did not take a list, and nothing of what is in it. */
    private inline fun <T> told(call: () -> T): T =
        try {
            call()
        } catch (e: RefusedException) {
            Log.w(TAG, "The list is not taken (${e.javaClass.simpleName})")
            throw e
        }
}

/** The spots of the list that are switched on. */
internal fun List<RefusedEntry>.spots(): List<KeptSpot> =
    filter { it.enabled }.mapNotNull { entry -> (entry.place as? RefusedPlace.Spot)?.let { KeptSpot(it.point, entry.name) } }

/** The whole streets of the list that are switched on. One refused only in part is not among them. */
internal fun List<RefusedEntry>.wholeStreets(): List<AvoidedStreet> = filter { it.enabled }.mapNotNull { it.wholeStreet() }

/** The entries switched on that refuse only a part of a street. */
internal fun List<RefusedEntry>.partsOfStreets(): List<RefusedEntry> =
    filter { it.enabled && (it.place as? RefusedPlace.Street)?.stretch != null }

private fun RefusedEntry.wholeStreet(): AvoidedStreet? =
    (place as? RefusedPlace.Street)
        ?.takeIf { it.stretch == null }
        ?.let { AvoidedStreet(name.orEmpty(), it.points, emptyList()) }

/** The state with this list, and what is read of it to ask for a route. */
internal fun UiState.withRefused(entries: List<RefusedEntry>): UiState {
    // The next entry can be given the number of one taken off the list, and is not lifted by it.
    val gone = refused.map { it.id }.toSet() - entries.map { it.id }.toSet()
    return copy(
        refused = entries,
        lifted = lifted - gone,
        keptAvoided = entries.spots(),
        keptStreets = entries.wholeStreets(),
    )
}

/** The entries in force: switched on, within their hours, and not lifted for this trip, with the roads found closed on it. */
internal fun UiState.refusedNow(): List<RefusedEntry> =
    refused.filter { it.enabled && it.id !in lifted && it.id !in outsideHours } + closedEntries(closed) + zoneEntries(zonesOff)

/** The places the driver refuses, kept on this device only, in the form of the core. Used from the main thread. */
internal class KeptAvoided(
    private val texts: KeptTexts,
    private val core: RefusedCore,
    private val state: MutableStateFlow<UiState>,
) {
    constructor(context: Context, state: MutableStateFlow<UiState>) : this(KeptPreferences(context), NativeRefusedCore, state)

    fun load() {
        val kept = texts.read(LIST_KEY)?.withoutEndBreak()
        val entries = if (kept == null) fromOld() else read(kept)
        state.update { it.withRefused(entries.orEmpty()).copy(refusedLost = entries == null) }
    }

    /** Keeps a spot, under the name of a place the app knows there, else of the street. */
    fun keep(
        spot: Point,
        street: String?,
    ) {
        val now = state.value
        val name = placeNameAt(now.places + now.recent, spot) ?: street
        add(RefusedPlace.Spot(spot), name) { (it.place as? RefusedPlace.Spot)?.point == spot }
    }

    fun forget(spot: Point) = drop { (it.place as? RefusedPlace.Spot)?.point == spot }

    /** Keeps a whole street. What one route missed is of that route, and the next one learns it again. */
    fun keepStreet(street: AvoidedStreet) {
        val named = street.copy(name = wholeText(street.name, MAX_NAME))
        val place = RefusedPlace.Street(points = street.points, stretch = null, oneWay = false)
        add(place, named.name) { it.wholeStreet()?.isSameAs(named) == true }
    }

    fun forgetStreet(street: AvoidedStreet) = drop { it.wholeStreet()?.isSameAs(street) == true }

    /** Takes a changed list. False when the core does not, as over one of its limits: the list is then as it was. */
    fun save(entries: List<RefusedEntry>): Boolean =
        try {
            val kept = core.write(entries)
            // Read back for the ids the core gave.
            val read = core.read(kept)
            texts.write(mapOf(LIST_KEY to kept.withoutEndBreak()))
            state.update { it.withRefused(read).copy(refusedLost = false) }
            true
        } catch (_: RefusedException) {
            false
        }

    /** The list as a backup keeps it. Null with nothing on it. */
    fun backup(): String? =
        state.value.refused.takeIf { it.isNotEmpty() }?.let { entries ->
            try {
                core.write(entries)
            } catch (_: RefusedException) {
                null
            }
        }

    /** Adds the places of a backup to the list. Those already on it stay as they are, and what has no room is left out. */
    fun restore(text: String): Kept {
        val now = state.value.refused
        val added =
            try {
                core.read(text).filter { entry -> now.none { it.place == entry.place } }.map { it.copy(id = 0u) }
            } catch (_: RefusedException) {
                return Kept.None
            }
        if (added.isEmpty() || save(now + added)) return Kept.All
        // The core has the limits. The list of a backup is short, so the most that fit are found by trying.
        val fits = (added.lastIndex downTo 1).any { count -> save(now + added.take(count)) }
        return if (fits) Kept.Some else Kept.None
    }

    /** Adds an entry, or switches the one that is there already back on. */
    private fun add(
        place: RefusedPlace,
        name: String?,
        isSame: (RefusedEntry) -> Boolean,
    ) {
        val entries = state.value.refused
        if (entries.any(isSame)) {
            if (entries.none { isSame(it) && it.enabled }) save(entries.map { if (isSame(it)) it.copy(enabled = true) else it })
        } else {
            save(entries + RefusedEntry(id = 0u, name = name?.let { wholeText(it, MAX_NAME) }, enabled = true, place = place))
        }
    }

    private fun drop(isIt: (RefusedEntry) -> Boolean) {
        save(state.value.refused.filterNot(isIt))
    }

    /** Null when the core cannot read it: the driver is told, since nothing is avoided any more. */
    private fun read(kept: String): List<RefusedEntry>? =
        try {
            core.read(kept)
        } catch (_: RefusedException) {
            texts.write(mapOf(DAMAGED_KEY to kept))
            null
        }

    /** Moves what an earlier version kept into the list. It goes only once the list is written. */
    private fun fromOld(): List<RefusedEntry>? {
        val spots = texts.read(OLD_SPOTS_KEY).orEmpty()
        val streets = texts.read(OLD_STREETS_KEY).orEmpty()
        if (spots.isBlank() && streets.isBlank()) return emptyList()
        return try {
            val entries = core.fromOld(spots, streets)
            texts.write(mapOf(LIST_KEY to core.write(entries).withoutEndBreak(), OLD_SPOTS_KEY to null, OLD_STREETS_KEY to null))
            entries
        } catch (_: RefusedException) {
            null
        }
    }
}
