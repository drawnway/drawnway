package app.drawnway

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

/** The marked places, in the order of the marks. A mark whose place is gone is left out. */
internal fun markedPlaces(
    places: List<PlacePin>,
    marks: Map<PlaceMark, String>,
): List<Pair<PlaceMark, PlacePin>> =
    PlaceMark.entries.mapNotNull { mark -> places.firstOrNull { it.id != null && it.id == marks[mark] }?.let { mark to it } }

/**
 * The marks after a backup is restored into [saved]. A mark the driver has now stays, and so
 * does the mark a place carries. A place of the backup that was saved already, under another
 * id, is found by where it is and what it is called.
 */
internal fun restoredMarks(
    marks: Map<PlaceMark, String>,
    saved: List<PlacePin>,
    backup: BackupItem.Places,
): Map<PlaceMark, String> =
    backup.marks.entries.fold(marks) { now, (mark, id) ->
        val was = backup.places.firstOrNull { it.id == id }
        val place = saved.firstOrNull { it.id == id } ?: saved.firstOrNull { was != null && it.point == was.point && it.name == was.name }
        val target = place?.id
        if (target == null || mark in now || target in now.values) now else now + (mark to target)
    }
