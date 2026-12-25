package app.drawnway

import app.drawnway.core.AvoidedStreet
import app.drawnway.core.Point
import app.drawnway.core.ProblemKind
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RoadChoice

/** A route asked for with nothing of the list kept off, and what of the list it goes through. */
data class BlockedWay(
    val choice: RoadChoice,
    val entered: List<Entered>,
) {
    internal val entries: Set<UInt> get() = entered.mapNotNull { it.refused }.toSet()
}

/** The whole streets of the list this route runs along, among those [near] it. The device cannot tell these by the line alone. */
internal fun List<RefusedEntry>.along(
    choice: RoadChoice,
    near: List<AvoidedStreet>,
): List<Entered> {
    val names = choice.stillAlong.map { it.street }.toSet()
    val met = near.filter { it.name in names }
    return filter { entry -> listOf(entry).wholeStreets().any { street -> met.any(street::isSameAs) } }
        .map { Entered(ProblemKind.REFUSED_STREET, it.name, it.id) }
}

/**
 * The ways worth offering beside [offered], the quickest first: those that go only through what the
 * driver put on the list [mine]. A closed road or a plate zone is not theirs to let through here.
 */
internal fun List<BlockedWay>.toOffer(
    offered: List<RoadChoice>,
    mine: Set<UInt>,
): List<BlockedWay> =
    filter { it.entries.isNotEmpty() && mine.containsAll(it.entries) }
        .filter { way -> offered.none { it.timeS == way.choice.timeS && it.lengthM == way.choice.lengthM } }
        .sortedBy { it.choice.timeS }

/** The plan with the blocked way at [index] let through and selected, and any other that [lifted] now lets through too. */
internal fun RoadPlan.unblocked(
    index: Int,
    lifted: Set<UInt>,
): RoadPlan {
    val picked = blocked.getOrNull(index) ?: return this
    val (open, still) = (listOf(picked) + (blocked - picked)).partition { lifted.containsAll(it.entries) }
    return copy(
        choices = open.map { it.choice } + choices,
        selected = 0,
        unlit = open.map { null } + choices.indices.map(unlit::getOrNull),
        entered = open.map { emptyList<Entered>() } + choices.indices.map { entered.getOrNull(it).orEmpty() },
        improving = false,
        blocked = still,
    )
}

/** The seconds a blocked way saves over the quickest one offered. Null when there is nothing to speak of. */
internal fun RoadPlan.savedBy(way: BlockedWay): Double? {
    val quickest = choices.minByOrNull { it.timeS } ?: return null
    return costOver(quickest, way.choice)?.seconds?.takeIf { it > 0.0 }
}

/** The blocked ways, drawn fainter than the routes offered. */
internal fun RoadPlan.blockedLines(): List<List<Point>> = if (choosing) blocked.map { it.choice.line } else emptyList()
