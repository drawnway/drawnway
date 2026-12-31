package app.drawnway

import app.drawnway.core.AvoidedStreet
import app.drawnway.core.Point
import app.drawnway.core.ProblemKind
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RoadChoice
import app.drawnway.core.RouteProblem

/** A route asked for with nothing of the list kept off, and what of the list it goes through. */
data class BlockedWay(
    val choice: RoadChoice,
    val entered: List<Entered>,
    /** Its parts on what it goes through, marked on the map while it is looked at. */
    val through: List<RouteProblem> = emptyList(),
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

/** The parts of this route on the whole streets of the list [near] it. */
internal fun RoadChoice.partsOn(near: List<AvoidedStreet>): List<RouteProblem> {
    val names = near.map { it.name }.toSet()
    return stillAlong
        .filter { it.street in names && it.line.size > 1 }
        .map { RouteProblem(ProblemKind.REFUSED_STREET, 0.0, 0.0, it.at, it.street, it.line) }
}

/**
 * The ways worth offering beside [offered]: those that go only through what the driver put on the
 * list [mine]. A closed road or a plate zone is not theirs to let through here. The quickest goes
 * first for who asks for that. For any other [wanted] kind of route the service has them in order.
 */
internal fun List<BlockedWay>.toOffer(
    offered: List<RoadChoice>,
    mine: Set<UInt>,
    wanted: RouteChoice,
): List<BlockedWay> =
    filter { it.entries.isNotEmpty() && mine.containsAll(it.entries) }
        .filter { way -> offered.none { it.timeS == way.choice.timeS && it.lengthM == way.choice.lengthM } }
        .let { ways -> if (wanted == RouteChoice.Fastest) ways.sortedBy { it.choice.timeS } else ways }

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
        lanes = open.map { null } + choices.indices.map(lanes::getOrNull),
        entered = open.map { emptyList<Entered>() } + choices.indices.map { entered.getOrNull(it).orEmpty() },
        improving = false,
        // It was the driver who let it through: what is found later does not take its place.
        byDriver = true,
        blocked = still,
        looked = null,
    )
}

/** The seconds a blocked way saves over the quickest one offered. Null when there is nothing to speak of. */
internal fun RoadPlan.savedBy(way: BlockedWay): Double? {
    val quickest = choices.minByOrNull { it.timeS } ?: return null
    return costOver(quickest, way.choice)?.seconds?.takeIf { it > 0.0 }
}

/** The blocked ways, drawn fainter than the routes offered. The one looked at is drawn as a route is. */
internal fun RoadPlan.blockedLines(): List<List<Point>> =
    if (choosing) blocked.filter { it !== lookedAt }.map { it.choice.line } else emptyList()
