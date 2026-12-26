package app.drawnway

import java.util.UUID

/** A saved place the driver goes to most, one tap from the first screen. */
enum class PlaceMark(
    /** The name it is stored under. Never changed: it is on the devices. */
    internal val key: String,
) {
    Home("home"),
    Work("work"),
}

/**
 * The marks after one is given to a place, or taken away with a null id. A place has one mark
 * at most: home and work at the same place says nothing the driver can use.
 */
internal fun marksWith(
    marks: Map<PlaceMark, String>,
    mark: PlaceMark,
    id: String?,
): Map<PlaceMark, String> = if (id == null) marks - mark else marks.filterValues { it != id } + (mark to id)

/** What a place is being looked for to become, from the row of places on the first screen. */
enum class PlaceSlot(
    /** Null for one more favorite. */
    val mark: PlaceMark?,
) {
    Home(PlaceMark.Home),
    Work(PlaceMark.Work),
    Favorite(null),
}

/** The saved places that are neither home nor work. */
internal fun favorites(
    places: List<PlacePin>,
    marks: Map<PlaceMark, String>,
): List<PlacePin> = places.filter { it.id !in marks.values }

/**
 * Makes [place] the driver's home or work. A new address is written over the one there was. When the place is one saved
 * already, the old address stays as a favorite: the driver saved both, and only the mark moves.
 */
internal fun Places.keepAs(
    mark: PlaceMark,
    place: PlacePin,
    now: UiState,
) {
    val kept = now.entryFor(mark, place) { UUID.randomUUID().toString() }
    if (kept !in now.places) save(kept, kept.name.orEmpty())
    mark(mark, kept.id)
}

/** The entry a new home or work goes under: that of the place when it is saved already, else that of the address it replaces. */
internal fun UiState.entryFor(
    mark: PlaceMark,
    place: PlacePin,
    newId: () -> String,
): PlacePin = savedAt(places, place.point) ?: place.copy(id = marks[mark] ?: newId())

/** The marked places, in the order of the marks. A mark whose place is gone is left out. */
internal fun markedPlaces(
    places: List<PlacePin>,
    marks: Map<PlaceMark, String>,
): List<Pair<PlaceMark, PlacePin>> =
    PlaceMark.entries.mapNotNull { mark -> places.firstOrNull { it.id != null && it.id == marks[mark] }?.let { mark to it } }

/**
 * The marks after a backup is restored into [saved]. A mark the driver has now stays, and so
 * does the mark a place carries. The place a mark of the backup stands for is found by where
 * it is and what it is called, under the id it had or under another: an id alone proves
 * nothing, since the file gives it and a different place saved here may carry the same one.
 */
internal fun restoredMarks(
    marks: Map<PlaceMark, String>,
    saved: List<PlacePin>,
    backup: BackupItem.Places,
): Map<PlaceMark, String> =
    backup.marks.entries.fold(marks) { now, (mark, id) ->
        val was = backup.places.firstOrNull { it.id == id }
        val same = saved.filter { was != null && it.point == was.point && it.name == was.name }
        val target = (same.firstOrNull { it.id == id } ?: same.firstOrNull())?.id
        if (target == null || mark in now || target in now.values) now else now + (mark to target)
    }
