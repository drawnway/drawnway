package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedPlace
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/** The same limits as the core, asked here to say which one was reached. */
internal const val MAX_KEPT_AREAS = 20
internal const val MIN_CORNERS = 3
internal const val MAX_CORNERS = 50
internal const val MAX_REFUSED_NAME = 80

private const val CIRCLE_CORNERS = 24
private const val DEFAULT_RADIUS_M = 100
private const val METERS_PER_DEGREE = 111_320.0
private const val DEGREES_HALF = 180.0
private const val MAX_LAT = 90.0

/** Keeps a circle near a pole from spreading round the whole globe. */
private const val MIN_COS = 0.01

internal enum class RefusedKind(
    val max: Int,
) {
    Street(MAX_AVOIDED_STREETS),
    Spot(MAX_KEPT_AVOIDED),
    Area(MAX_KEPT_AREAS),
}

internal fun RefusedPlace.kind(): RefusedKind =
    when (this) {
        is RefusedPlace.Street -> RefusedKind.Street
        is RefusedPlace.Spot -> RefusedKind.Spot
        is RefusedPlace.Area -> RefusedKind.Area
    }

/** Entries switched off count too: they are kept all the same. */
internal fun List<RefusedEntry>.isFull(kind: RefusedKind): Boolean = count { it.place.kind() == kind } >= kind.max

/** What adding a place to the list comes to. */
internal sealed interface Addition {
    data class Added(
        val entries: List<RefusedEntry>,
    ) : Addition

    /** It was there, switched off. */
    data class SwitchedOn(
        val entries: List<RefusedEntry>,
        val id: UInt,
    ) : Addition

    data object AlreadyThere : Addition

    data class Full(
        val kind: RefusedKind,
    ) : Addition
}

internal fun List<RefusedEntry>.adding(
    place: RefusedPlace,
    name: String?,
): Addition {
    val clean = name?.let { wholeText(it.trim(), MAX_REFUSED_NAME) }?.takeIf { it.isNotEmpty() }
    val there = firstOrNull { it.holds(place, clean) }
    return when {
        there?.enabled == true -> Addition.AlreadyThere

        there != null -> Addition.SwitchedOn(map { if (it.id == there.id) it.copy(enabled = true) else it }, there.id)

        isFull(place.kind()) -> Addition.Full(place.kind())

        // The core gives the new entry its id.
        else -> Addition.Added(this + RefusedEntry(id = 0u, name = clean, enabled = true, place = place))
    }
}

private fun RefusedEntry.holds(
    other: RefusedPlace,
    otherName: String?,
): Boolean {
    val mine = place.wholeStreet()
    val theirs = other.wholeStreet()
    // One name can be a street in many towns, so a whole street is told by where it was found too.
    return if (mine != null && theirs != null) {
        name == otherName && mine.points.firstOrNull() == theirs.points.firstOrNull()
    } else {
        place == other
    }
}

/** This place as a street refused from end to end. Null for anything else. */
private fun RefusedPlace.wholeStreet(): RefusedPlace.Street? = (this as? RefusedPlace.Street)?.takeIf { it.stretch == null }

/** A change to the list that can be taken back. */
internal sealed interface RefusedUndo {
    data class Added(
        val id: UInt,
    ) : RefusedUndo

    data class SwitchedOn(
        val id: UInt,
    ) : RefusedUndo

    data class Deleted(
        val entry: RefusedEntry,
        val index: Int,
    ) : RefusedUndo
}

/** The list with [undo] applied, and nothing else that changed since taken back. */
internal fun List<RefusedEntry>.undone(undo: RefusedUndo): List<RefusedEntry> =
    when (undo) {
        is RefusedUndo.Added -> {
            filterNot { it.id == undo.id }
        }

        is RefusedUndo.SwitchedOn -> {
            map { if (it.id == undo.id) it.copy(enabled = false) else it }
        }

        is RefusedUndo.Deleted -> {
            // An entry added meanwhile may have been given its id.
            val entry = if (any { it.id == undo.entry.id }) undo.entry.copy(id = 0u) else undo.entry
            toMutableList().apply { add(undo.index.coerceIn(0, size), entry) }
        }
    }

internal enum class AreaShape { Corners, Circle }

/** Why the core does not take an area. */
internal enum class AreaProblem {
    CrossesItself,
    TooLarge,

    /** It is kept all the same: a route through it is told, and no way around it can be asked for. */
    OnlyTold,
    Other,
    ;

    val canBeSaved: Boolean get() = this == OnlyTold
}

/** An area while it is drawn: its corners one tap at a time, or a circle of a size. */
internal data class AreaDraft(
    val shape: AreaShape = AreaShape.Corners,
    val corners: List<Point> = emptyList(),
    val center: Point? = null,
    val radiusM: Int = DEFAULT_RADIUS_M,
) {
    val full: Boolean get() = shape == AreaShape.Corners && corners.size >= MAX_CORNERS

    fun tap(at: Point): AreaDraft =
        when {
            shape == AreaShape.Circle -> copy(center = at)
            full -> this
            else -> copy(corners = corners + at)
        }

    fun undo(): AreaDraft = copy(corners = corners.dropLast(1))

    /** What would be saved. A circle becomes corners too. */
    fun polygon(): List<Point> =
        when (shape) {
            AreaShape.Corners -> corners
            AreaShape.Circle -> center?.let { circleAround(it, radiusM) }.orEmpty()
        }
}

/** A circle of [radiusM] as the corners of a polygon. Good for the small circles drawn here. */
internal fun circleAround(
    center: Point,
    radiusM: Int,
): List<Point> {
    val latStep = radiusM / METERS_PER_DEGREE
    val lngStep = latStep / max(cos(center.lat * PI / DEGREES_HALF), MIN_COS)
    return List(CIRCLE_CORNERS) { corner ->
        val angle = 2 * PI * corner / CIRCLE_CORNERS
        val lat = (center.lat + latStep * sin(angle)).coerceIn(-MAX_LAT, MAX_LAT)
        // Across the line where east meets west, the longitude goes on from the other side.
        val lng = (center.lng + lngStep * cos(angle) + DEGREES_HALF).mod(2 * DEGREES_HALF) - DEGREES_HALF
        Point(lat, lng)
    }
}

/** The two taps that mark a part of a street. A third one starts again. */
internal data class StretchMarks(
    val from: Point? = null,
    val to: Point? = null,
) {
    fun tap(at: Point): StretchMarks = if (from == null || to != null) StretchMarks(at) else copy(to = at)
}
