package app.drawnway

private const val FIELDS = 5

/** The time and the stops come after the name, and an index written before them has neither. */
private const val ALL_FIELDS = 13
private const val STAGE_FIELD = 7
private const val FOLDER_FIELD = 8
private const val VIA_FIELD = 9
private const val RENAMED_FIELD = 10
private const val SPARE_FIELD = 11
private const val STREET_FIELD = 12
private const val YES = "1"

/** A route kept in the app, as the list shows it. The file itself is read only when opened. */
data class SavedRoute(
    val id: String,
    val name: String?,
    val lengthMeters: Double,
    val turns: Int,
    val addedAtMillis: Long,
    /** The line as a small drawing. Empty for a route kept before drawings were. */
    val shape: List<Float> = emptyList(),
    /** How long it takes to drive, for a route planned here. */
    val seconds: Double? = null,
    /** How many stops it has on the way. Zero also for one kept before they were counted. */
    val stops: Int = 0,
    val folder: InFolder? = null,
    /** The road that tells a searched route from the others there were to its place. */
    val via: String? = null,
    /** Whether the driver gave it its name, which may look like one given here. */
    val renamed: Boolean = false,
    /** Put there by a trip that calculated its route again. It goes with the trip, unless the driver names it. */
    val spare: Boolean = false,
    /** The street a calculated route ends on. */
    val endStreet: String? = null,
) {
    /** What to call it on the screen. What a route is known by stays its [name]: many places share a street. */
    val title: String? get() = if (renamed) name else routeTitle(name, endStreet)
}

/** The folder a route is kept in. In one driven as a journey each route has its [stage], counted from one. */
data class InFolder(
    val name: String,
    val stage: Int? = null,
)

internal fun LoadedRoute.entry(
    id: String,
    name: String?,
    addedAtMillis: Long,
    shape: List<Float>,
    folder: InFolder?,
) = SavedRoute(id, name, lengthMeters, turns, addedAtMillis, shape, seconds, stops.size, folder, endStreet = endStreet)

/**
 * The [street] to tell a route [name] by, with a number when one of these is told by it already. One [known] before
 * keeps what it had. One of a trip is not there to stay and gets no number.
 */
internal fun List<SavedRoute>.streetFor(
    street: String?,
    name: String?,
    known: SavedRoute?,
    spare: Boolean,
): String? {
    val shown = street != null && !spare && routeTitle(name, street) == street
    return known?.endStreet ?: if (shown) uniqueName(street, filterNot { it.spare }.mapNotNull { it.title }) else street
}

/** Whether the driver did nothing to it since it [was] read. */
internal fun SavedRoute.isAsItWas(was: SavedRoute): Boolean =
    id == was.id && name == was.name && renamed == was.renamed && folder == was.folder && stops == was.stops

/** The route as a line of the index of the library. A name holds no tab. */
internal fun SavedRoute.line(): String =
    listOf(
        id,
        lengthMeters,
        turns,
        addedAtMillis,
        name.orEmpty(),
        seconds ?: "",
        stops,
        folder?.stage ?: "",
        folder?.name.orEmpty(),
        via.orEmpty(),
        if (renamed) YES else "",
        if (spare) YES else "",
        endStreet.orEmpty(),
    ).joinToString("\t")

/** The route a [line] of the index tells of, or null for a broken one. */
internal fun parseEntry(line: String): SavedRoute? {
    val fields = line.split('\t', limit = ALL_FIELDS)
    if (fields.size < FIELDS) return null
    val (id, lengthText, turnsText, addedText, name) = fields
    val length = lengthText.toDoubleOrNull()
    val turns = turnsText.toIntOrNull()
    val added = addedText.toLongOrNull()
    return if (length == null || turns == null || added == null) {
        null
    } else {
        SavedRoute(
            id,
            name.ifEmpty { null },
            length,
            turns,
            added,
            seconds = fields.getOrNull(FIELDS)?.toDoubleOrNull(),
            stops = fields.getOrNull(FIELDS + 1)?.toIntOrNull() ?: 0,
            folder = fields.getOrNull(FOLDER_FIELD)?.ifEmpty { null }?.let { InFolder(it, fields[STAGE_FIELD].toIntOrNull()) },
            via = fields.getOrNull(VIA_FIELD)?.ifEmpty { null },
            renamed = fields.getOrNull(RENAMED_FIELD) == YES,
            spare = fields.getOrNull(SPARE_FIELD) == YES,
            endStreet = fields.getOrNull(STREET_FIELD)?.ifEmpty { null },
        )
    }
}

/** Corrects the number of turns of a route, once its roads say more than its line did. */
internal fun RouteLibrary.count(
    id: String,
    turns: Int,
): List<SavedRoute> = arrange { map { if (it.id == id) it.copy(turns = turns) else it } }

/** The routes to list. One a trip put there is not the driver's, and is only of use to take that trip up again. */
internal val UiState.ownRoutes: List<SavedRoute> get() = saved.filterNot(SavedRoute::spare)

/** The routes of a trip that the driver has put to use, by planning a drive on one or keeping its map. */
internal fun UiState.usedSpares(plans: List<PlannedDrive>): Set<String> {
    val used = plans.mapNotNullTo(HashSet()) { it.routeId } + maps.mapNotNull { it.route?.routeId } + listOfNotNull(mapRoute)
    return saved.filter { it.spare && it.id in used }.mapTo(HashSet()) { it.id }
}

/**
 * Takes out what trips that never ended left behind, when it was made [before] a time. The route [needed] to take one up
 * again stays. So does a new one: its map or plan may be kept while the note that makes it the driver's was lost, and each
 * start of the app writes that note again once the maps and the plans are read.
 */
internal fun RouteLibrary.sweep(
    needed: String?,
    before: Long,
): List<SavedRoute> {
    arrange { filterNot { it.spare && it.id != needed && it.addedAtMillis < before } }
    // Reading the list removes the files it no longer names.
    return list()
}

/** Makes the routes of a trip the driver has done something with theirs, to stay. */
internal fun RouteShelf.settle(ids: Set<String>) {
    if (ids.isNotEmpty()) arrange { map { if (it.id in ids) it.copy(spare = false) else it } }
}
