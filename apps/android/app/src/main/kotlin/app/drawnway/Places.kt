package app.drawnway

import android.content.Context
import android.os.LocaleList
import androidx.core.content.edit
import app.drawnway.core.PlaceReadException
import app.drawnway.core.Point
import app.drawnway.core.nameInPlace
import app.drawnway.core.readPlace
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale
import java.util.UUID

private const val STORE = "places"
private const val KEY = "saved"
private const val KEY_RECENT = "recent"
private const val FIELD = '\t'
private const val FIELDS = 4
private const val LINE = '\n'
internal const val MAX_PLACES = 200

/** More than the core reads, on purpose: see [Places.show]. */
internal const val MAX_PLACE_TEXT = 1_024

/** What is said of the place on screen, which means nothing once it is put away. */
private val PLACE_PROBLEMS =
    setOf(
        Problem.PlaceUnread,
        Problem.PlacesFull,
        Problem.NoRoad,
        Problem.TooFar,
        Problem.NoRoadAround,
        Problem.NoPosition,
        Problem.RoadService,
    )

private const val MAX_PLACE_NAME = 80

/** With [place] on the map, unless a route or a trip has it. */
internal fun UiState.lookingAt(place: PlacePin): UiState =
    if (phase == Phase.Idle) copy(place = place, problem = null, note = null) else this

/** With the place put away, and what was said of it. */
internal fun UiState.withoutPlace(): UiState = copy(place = null, problem = problem.takeUnless(PLACE_PROBLEMS::contains), note = null)

/** A name another app gave a place, as short as one the driver saves. */
internal fun placeName(given: String): String? = cleanName(given)?.let { wholeText(it, MAX_PLACE_NAME).trimEnd() }

internal const val MAX_ID = 64
private const val MAX_LAT = 90.0
private const val MAX_LNG = 180.0

/** A place with no address: a point that was typed, pasted, received or pressed on the map. */
data class PlacePin(
    val point: Point,
    val name: String? = null,
    /** Its entry among the saved places. Null for one that is only being looked at. */
    val id: String? = null,
    /** Only about there, as a house worked out from the ones around it. Not kept with a saved place. */
    val approximate: Boolean = false,
    /** The street of a place with no name, to show in the stead of its coordinates. */
    val street: String? = null,
) {
    /** What to call it on the screen. */
    val title: String get() = placeText(point).let { spot -> routeTitle(name ?: spot, street) ?: spot }
}

/** The saved places as the text they are stored in: one per line, the name last. */
internal fun encodePlaces(places: List<PlacePin>): String =
    places.filter { it.id != null }.joinToString(LINE.toString()) { place ->
        val name =
            place.name
                .orEmpty()
                .replace(LINE, ' ')
                // A lone carriage return ends a line too when the text is read back.
                .replace('\r', ' ')
                .replace(FIELD, ' ')
        listOf(place.id, place.point.lat, place.point.lng, name).joinToString(FIELD.toString())
    }

/**
 * What [encodePlaces] wrote, read back. The text can come from a backup file, so a line that is
 * not a place on Earth is left out and every length is bounded.
 */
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
    val north = lat.toDoubleOrNull()?.takeIf { it in -MAX_LAT..MAX_LAT }
    val east = lng.toDoubleOrNull()?.takeIf { it in -MAX_LNG..MAX_LNG }
    val point = if (north != null && east != null) Point(north, east) else null
    return point?.takeIf { id.isNotBlank() && id.length <= MAX_ID }?.let { PlacePin(it, name.take(MAX_PLACE_NAME).ifBlank { null }, id) }
}

/** The saved places with those of a backup added, the ones already there left as they are. */
internal fun mergePlaces(
    saved: List<PlacePin>,
    restored: List<PlacePin>,
): List<PlacePin> {
    val ids = saved.mapNotNullTo(HashSet(), PlacePin::id)
    val known = saved.mapTo(HashSet()) { it.point to it.name }
    val added = restored.filter { it.id != null && it.id !in ids && (it.point to it.name) !in known }.distinctBy(PlacePin::id)
    return saved + added
}

/** A place as the destination of a trip: its name, its dot on the map and no line. */
internal fun routeTo(place: PlacePin): LoadedRoute =
    LoadedRoute(
        name = place.name ?: placeText(place.point),
        lengthMeters = 0.0,
        turns = 0,
        line = emptyList(),
        places = listOf(place.point),
        toPlace = place.point,
        endStreet = place.street,
    )

/** How much of what a backup holds was put back. */
enum class Kept { All, Some, None }

/** How many of the places of a backup fit, from the count saved before and the count with them. */
internal fun keptOf(
    before: Int,
    merged: Int,
): Kept =
    when {
        merged <= MAX_PLACES -> Kept.All
        before < MAX_PLACES -> Kept.Some
        else -> Kept.None
    }

/** The saved places with one more, or renamed. Null when it is new and there is no room for it. */
internal fun withSaved(
    saved: List<PlacePin>,
    kept: PlacePin,
): List<PlacePin>? {
    val others = saved.filter { it.id != kept.id }
    return if (others.size >= MAX_PLACES) null else listOf(kept) + others
}

/** Home and work as stored, for what is drawn with the app closed. Reads a file: call it off the main thread. */
internal fun storedMarkedPlaces(context: Context): List<Pair<PlaceMark, PlacePin>> {
    val store = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
    val marks = PlaceMark.entries.mapNotNull { mark -> store.getString(mark.key, null)?.let { mark to it } }.toMap()
    return markedPlaces(decodePlaces(store.getString(KEY, null).orEmpty()), marks)
}

/**
 * The place on screen and the places saved. A place is shown when no route is open: a route
 * the driver chose is never pushed aside by a place.
 *
 * Used from the main thread only.
 */

internal class Places(
    context: Context,
    private val state: MutableStateFlow<UiState>,
    private val near: () -> Point? = { null },
    private val newId: () -> String = { UUID.randomUUID().toString() },
    /** Runs what talks to the launcher off the main thread. */
    private val background: (() -> Unit) -> Unit = { it() },
) {
    private val appContext = context.applicationContext
    private val store by lazy { appContext.getSharedPreferences(STORE, Context.MODE_PRIVATE) }

    fun load() {
        val saved = decodePlaces(store.getString(KEY, null).orEmpty())
        val marks = PlaceMark.entries.mapNotNull { mark -> store.getString(mark.key, null)?.let { mark to it } }.toMap()
        // A mark is kept only with its place: one left behind would name nothing.
        val kept = markedPlaces(saved, marks)
        val recent = decodeRecent(store.getString(KEY_RECENT, null).orEmpty())
        state.update { it.copy(places = saved, marks = kept.associate { (mark, place) -> mark to place.id.orEmpty() }, recent = recent) }
        publish(kept)
    }

    /**
     * Shows the place a text names. Answers why not, or null when it was read. A text too long
     * is refused whole: cut, its beginning could read as a place the text never named.
     */
    fun show(
        text: String,
        /** Make it the destination at once, as an app that asks for guidance means. */
        go: Boolean = false,
        /** Typed here, and so in the language of the app. A text from another app is not. */
        typed: Boolean = true,
    ): PlaceReadException? =
        try {
            val place = read(text, typed)
            look(place)
            if (go) headFor(place)
            null
        } catch (refused: PlaceReadException) {
            refused
        }

    /** The place a text gives the coordinates of. One the driver saved comes under the name it was given. */
    @Throws(PlaceReadException::class)
    fun read(
        text: String,
        typed: Boolean = true,
    ): PlacePin {
        if (tooLongForAPlace(text)) throw PlaceReadException.NotCoordinates()
        val language = if (typed) coreLanguage(state.value.languageTag()) else null
        val point = readPlace(wholeText(text.trim(), MAX_PLACE_TEXT), near(), language)
        return savedAt(state.value.places, point) ?: PlacePin(point, nameInPlace(wholeText(text.trim(), MAX_PLACE_TEXT))?.let(::placeName))
    }

    /**
     * The text of a place another app handed over while a route was in its way. Read and
     * written on the main thread. It lasts as long as the trip does, and is never stored.
     */
    var waiting: String? = null

    /** Whether a place can be shown now: only when no route is open or being opened. */
    val isFree: Boolean get() = state.value.phase == Phase.Idle

    fun pin(
        point: Point,
        name: String? = null,
        approximate: Boolean = false,
    ) = look(PlacePin(point, name, approximate = approximate))

    /**
     * Makes the place the destination, ready to start for. No road is known to it, so it is a
     * trip with no line: see [LoadedRoute.toPlace].
     */
    fun headFor(place: PlacePin): Boolean {
        var ready = false
        state.update {
            ready = it.phase == Phase.Idle
            if (ready) it.copy(phase = Phase.Ready, route = routeTo(place), place = null, problem = null) else it
        }
        return ready
    }

    /**
     * Puts away a place that is only waiting to be started for, or was arrived at, so that
     * another one can take the screen. Answers whether there is room now. A route from a file
     * and a trip under way stay.
     */
    fun makeRoom(): Boolean {
        state.update { if (it.holdsOnlyAPlace()) it.withoutRoute() else it }
        return state.value.phase == Phase.Idle
    }

    /** Remembers where the trip that just started goes, as the newest of the recent places. */
    fun wentTo(route: LoadedRoute) {
        val gone = state.value.placeGoneTo(route) ?: return
        val place = savedAt(state.value.places, gone.point) ?: gone
        val recent = recentWith(state.value.recent, place)
        store.edit { putString(KEY_RECENT, encodeRecent(recent)) }
        state.update { it.copy(recent = recent) }
        val mark =
            state.value.marks.entries
                .firstOrNull { it.value == place.id }
                ?.key ?: return
        background { reportPlaceShortcutUsed(appContext, mark) }
    }

    /** Forgets [only] one of the places trips were started to, or all of them. The saved ones stay. */
    fun clearRecent(only: PlacePin? = null) {
        val left = if (only == null) emptyList() else recentWithout(state.value.recent, only)
        store.edit { if (left.isEmpty()) remove(KEY_RECENT) else putString(KEY_RECENT, encodeRecent(left)) }
        state.update { it.copy(recent = left) }
    }

    /** Shows one of the saved places. */
    fun open(id: String) {
        state.value.places
            .firstOrNull { it.id == id }
            ?.let(::look)
    }

    /** Shows [place] on the map, with nothing yet said of it. A trip or a route open stays. */
    internal fun look(place: PlacePin) = state.update { it.lookingAt(place) }

    fun close() {
        state.update(UiState::withoutPlace)
    }

    /**
     * Saves a place under a name, or renames it when it is saved already. The place is the one
     * the name was asked for, which may no longer be the one on screen.
     */
    fun save(
        place: PlacePin,
        name: String,
    ) {
        val named =
            place
                .copy(
                    name = wholeText(name.trim().ifEmpty { place.street.orEmpty() }, MAX_PLACE_NAME).ifBlank { null },
                    id = place.id ?: newId(),
                )
        // Told before it was saved. It is the driver's own place from here on.
        val kept = named.copy(approximate = false)
        val all = withSaved(state.value.places, kept)
        if (all == null) {
            state.update { it.copy(problem = Problem.PlacesFull) }
            return
        }
        write(all)
        state.update { if (it.place?.point == place.point && it.place.id == place.id) it.copy(place = kept) else it }
    }

    /** Marks a saved place as home or work, or takes the mark away with a null id. */
    fun mark(
        mark: PlaceMark,
        id: String?,
    ) {
        if (id != null && state.value.places.none { it.id == id }) return
        writeMarks(marksWith(state.value.marks, mark, id))
    }

    /** Puts home and work on the icon of the app, in its language: after a change of either. */
    fun publish(marked: List<Pair<PlaceMark, PlacePin>> = markedPlaces(state.value.places, state.value.marks)) {
        val labels = appContext.withLocales(LocaleList.forLanguageTags(state.value.languageTag()))
        background { publishPlaceShortcuts(appContext, labels, marked) }
    }

    private fun writeMarks(marks: Map<PlaceMark, String>) {
        store.edit { for (mark in PlaceMark.entries) putString(mark.key, marks[mark]) }
        state.update { it.copy(marks = marks) }
        publish(markedPlaces(state.value.places, marks))
    }

    /** Takes a place out of the saved ones, with its mark. It stays on screen if it is there. */
    fun forget(id: String) {
        if (id in state.value.marks.values) writeMarks(state.value.marks.filterValues { it != id })
        write(state.value.places.filter { it.id != id })
        state.update { if (it.place?.id == id) it.copy(place = it.place.copy(id = null)) else it }
    }

    /**
     * Adds the places of a backup to the saved ones. One that is saved already is not added
     * twice. Answers how many of them fit: the ones saved before are never the ones left out.
     * Home and work come back with them, where the driver has not chosen another since.
     */
    fun restore(backup: BackupItem.Places): Kept {
        val before = state.value.places.size
        val all = mergePlaces(state.value.places, backup.places)
        val kept = all.take(MAX_PLACES)
        write(kept)
        val marks = restoredMarks(state.value.marks, kept, backup)
        if (marks != state.value.marks) writeMarks(marks)
        return keptOf(before, all.size)
    }

    /**
     * Whether a text from another app names a place. Asked before what is on screen gives way
     * to it: a text that names none must not cost the driver the destination they have.
     */
    fun names(text: String): Boolean =
        !tooLongForAPlace(text) &&
            try {
                readPlace(wholeText(text.trim(), MAX_PLACE_TEXT), near(), null)
                true
            } catch (_: PlaceReadException) {
                false
            }

    /**
     * Says that a place another app handed over was not shown: it was [read] and has to wait
     * for the route to be closed, or it could not be read at all.
     */
    fun notShown(read: Boolean) {
        state.update { if (read) it.copy(note = Note.PlaceWaits) else it.copy(problem = Problem.PlaceUnread) }
    }

    private fun write(places: List<PlacePin>) {
        store.edit { putString(KEY, encodePlaces(places)) }
        state.update { it.copy(places = places) }
    }
}
