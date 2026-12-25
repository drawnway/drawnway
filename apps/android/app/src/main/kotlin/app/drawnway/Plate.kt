package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.Restrictions
import app.drawnway.core.VehicleKind
import app.drawnway.core.VehicleSize

private const val PLATE_MAX_CHARS = 16

/**
 * What the plate field takes of what was typed: letters and digits of any script, spaces and
 * dashes. Digits of other scripts become 0 to 9, which is what the core reads.
 */
internal fun plateInput(typed: String): String = allowed(typed).take(PLATE_MAX_CHARS)

/** The plate as it is kept, or null when nothing of one is left. */
internal fun cleanPlate(typed: String): String? =
    allowed(typed)
        .trim()
        .take(PLATE_MAX_CHARS)
        .trimEnd()
        .ifEmpty { null }

private fun allowed(typed: String): String = typed.mapNotNull(::plateChar).joinToString("")

private fun plateChar(typed: Char): Char? =
    when {
        typed.isDigit() -> typed.digitToIntOrNull()?.let { '0' + it }
        typed.isLetter() -> typed.uppercaseChar()
        typed == ' ' || typed == '-' -> typed
        else -> null
    }

/** What the core needs to tell which rules hold. It decides what counts as a truck. */
data class PlateVehicle(
    val kind: VehicleKind,
    val size: VehicleSize?,
)

/** A zone of the open route where the plate may not drive. */
data class PlateZone(
    val id: String,
    val name: String,
    /** When the restriction ends, in minutes of the day where the zone is, as its signs say it. */
    val endMin: Int,
    /** The boundary of the zone is a rough drawing of the real one. */
    val approximate: Boolean,
    /** The boundary, to ask for a way around it. */
    val outline: List<Point> = emptyList(),
)

/** What the route panel says about the plate. */
data class PlateNotice(
    /** The line of the route this was worked out for, so it is never shown on another. */
    val line: List<Point>,
    val zones: List<PlateZone>,
    /** The route enters a zone whose rule ran out: whether the plate may drive there is not known. */
    val outOfDate: Boolean,
)

/** Null when there is nothing to say. */
internal fun plateNotice(
    line: List<Point>,
    found: Restrictions,
): PlateNotice? {
    val zones = found.zones.map { PlateZone(it.zoneId, it.name, it.endMin.toInt(), it.approximate, it.outline) }
    val outOfDate = found.outOfDate.isNotEmpty()
    return if (zones.isEmpty() && !outOfDate) null else PlateNotice(line, zones, outOfDate)
}
