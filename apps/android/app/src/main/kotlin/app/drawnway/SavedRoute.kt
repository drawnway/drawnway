package app.drawnway

private const val FIELDS = 5

/** The time and the stops come after the name, and an index written before them has neither. */
private const val ALL_FIELDS = 7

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
)

internal fun LoadedRoute.entry(
    id: String,
    name: String?,
    addedAtMillis: Long,
    shape: List<Float>,
) = SavedRoute(id, name, lengthMeters, turns, addedAtMillis, shape, seconds, stops.size)

/** The route as a line of the index of the library. A name holds no tab. */
internal fun SavedRoute.line(): String =
    listOf(id, lengthMeters, turns, addedAtMillis, name.orEmpty(), seconds ?: "", stops).joinToString("\t")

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
        )
    }
}
