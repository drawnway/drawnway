package app.drawnway

import app.drawnway.core.AvoidedStreet
import app.drawnway.core.FloodPlace
import app.drawnway.core.Point
import app.drawnway.core.RoadChoice

/** The most stops on the way. The core asks the route service for no more. */
internal const val MAX_STOPS = 8

/** A road route being put together or driven: where to, through where, and the ways offered. */
data class RoadPlan(
    val destination: PlacePin? = null,
    /** In the order they are driven. */
    val stops: List<PlacePin> = emptyList(),
    /** The routes of the last answer, the one the service prefers first. */
    val choices: List<RoadChoice> = emptyList(),
    val selected: Int = 0,
    /** Several routes are shown and none is open yet. */
    val choosing: Boolean = false,
    /** The route was put aside to look for a place to stop at. */
    val adding: Boolean = false,
    /**
     * The route this plan last opened, by its entry in the library. The next one takes its
     * place there, so changing the stops five times does not leave five routes behind.
     */
    val draft: String? = null,
    /** The library route put aside to look for a stop, opened again when the driver adds none. */
    val asideId: String? = null,
    val asideReversed: Boolean = false,
    /** Another way than the one open was asked for, so a single one has to be told. */
    val again: Boolean = false,
    /** Spots whose road the route stays off. They last as long as the plan. */
    val avoided: List<Point> = emptyList(),
    /** Streets the route stays off from end to end. They last as long as the plan. */
    val streets: List<AvoidedStreet> = emptyList(),
    /** Whole zones the route stays out of, by their boundaries. Only the engine on the phone goes around these. */
    val zones: List<List<Point>> = emptyList(),
    /** Low emission zones the last answer went around, by their boundaries. Kept off while they are to be avoided. */
    val lowEmission: List<List<Point>> = emptyList(),
    /** Whether the low emission zones around were looked for, which a route opened again was not. */
    val emissionKnown: Boolean = false,
    /** The places that flood the last answer met while it rained hard there. Kept off when the way is asked for again on the road. */
    val floods: List<FloodPlace> = emptyList(),
    /** What the driver chose to avoid and the routes do not, or may not. Told again once one is open. */
    val notice: Problem? = null,
    /** For each of [choices], the crossings and turns without a light. Null where unknown. */
    val unlit: List<Int?> = emptyList(),
    /** For each of [choices], the mean lanes in the way driven. Null where unknown. */
    val lanes: List<Double?> = emptyList(),
    /** More ways are still being looked for. */
    val improving: Boolean = false,
    /** The driver tapped the route selected, which then stays so whatever comes after. */
    val byDriver: Boolean = false,
    /** The one of [choices] with clearly more street lights, found out at night only. */
    val wellLit: RoadChoice? = null,
    /** The one of [choices] that goes first because others flood more, while it rains hard there. */
    val drier: RoadChoice? = null,
    /** Those of [choices] that flood more than the driest of them. */
    val wetter: List<RoadChoice> = emptyList(),
    /** The one of [choices] of the kind the driver usually takes. */
    val usual: RoadChoice? = null,
    /** For each of [choices], the refused places it still enters. */
    val entered: List<List<Entered>> = emptyList(),
    /** The route there would be with nothing of the list kept off. Null while it is not known. */
    val free: RoadChoice? = null,
    /** Ways through what is on the list, offered to be let through and not to be driven as they are. */
    val blocked: List<BlockedWay> = emptyList(),
    /** The one of [blocked] the driver is looking at on the map. Looking lets nothing through. */
    val looked: Int? = null,
    /** Set once the trip ends at a car park near the place it is for. */
    val hunt: ParkingHunt? = null,
) {
    internal val chosen: RoadChoice? get() = choices.getOrNull(selected)

    /** The blocked way on the map in place of the route chosen. With no other route the first of them is. */
    internal val lookedAt: BlockedWay? get() = blocked.getOrNull(looked ?: if (choices.isEmpty()) 0 else -1).takeIf { choosing }

    /** The route a yes is for. None while a blocked way is on the map, as from a car screen drawn before it was. */
    internal val toOpen: RoadChoice? get() = chosen.takeIf { lookedAt == null }

    /** What keeping off the list adds to the route chosen, or null when that is nothing to speak of. */
    internal val avoidCost: AvoidCost? get() = chosen?.let { costOver(it, free) }

    /** Whether a place looked at can be added as a stop: only to a route being previewed or put aside. */
    internal val takesStops: Boolean get() = destination != null && (choosing || adding) && stops.size < MAX_STOPS

    internal fun selecting(index: Int): RoadPlan = if (index in choices.indices) copy(selected = index) else this

    /** Selected by the driver, who is done looking at a blocked way. */
    internal fun picking(index: Int): RoadPlan = selecting(index).copy(looked = null, byDriver = true)
}

/** From the start of [line] through the stops to its end. */
internal fun RoadPlan.waypoints(line: List<Point>): List<Point> =
    listOfNotNull(line.firstOrNull()) + stops.map { it.point } + line.takeLast(1)

/** The stops with one more at the end, or null when there is no room for it. */
internal fun stopsWith(
    stops: List<PlacePin>,
    stop: PlacePin,
): List<PlacePin>? = if (stops.size < MAX_STOPS) stops + stop else null

/** The stops still ahead, [left] of them, after a new one the driver goes to first. Null with no room for it. */
internal fun stopsAfterNew(
    stops: List<PlacePin>,
    stop: PlacePin,
    left: Int,
): List<PlacePin>? = stops.takeLast(left.coerceIn(0, stops.size)).takeIf { it.size < MAX_STOPS }?.let { listOf(stop) + it }

/** The stops with the one at [index] moved [by] places, or null when that leads nowhere. */
internal fun movedStop(
    stops: List<PlacePin>,
    index: Int,
    by: Int,
): List<PlacePin>? {
    val to = index + by
    if (index !in stops.indices || to !in stops.indices || by == 0) return null
    return stops.toMutableList().apply { add(to, removeAt(index)) }
}

internal fun withoutStop(
    stops: List<PlacePin>,
    index: Int,
): List<PlacePin>? = if (index in stops.indices) stops.filterIndexed { at, _ -> at != index } else null

/** The stops of a trip still to be made once the next one is left out. [left] counts those ahead. */
internal fun stopsAfterSkip(
    stops: List<PlacePin>,
    left: Int,
): List<PlacePin> = stops.takeLast(left.coerceIn(0, stops.size)).drop(1)

/**
 * Whether a stop of the trip can be left out. Only on a road route: the way is asked for again,
 * and a line the driver drew or brought in is never replaced by one.
 */
internal fun UiState.canSkipStop(): Boolean = phase == Phase.Driving && !demo && (plan.destination != null || route?.calculated == true)

/**
 * The plan of the trip on the road. A route opened again from the library comes with none: it
 * ends at the end of its line, and its stops are those the core read from its file.
 */
internal fun planUnderWay(
    plan: RoadPlan,
    route: LoadedRoute,
): RoadPlan? {
    if (plan.destination != null) return plan
    val end = route.line.lastOrNull() ?: return null
    return RoadPlan(destination = PlacePin(end, route.name), stops = route.stops)
}

/** Where the plan goes, marked on the map while no route of it is open. */
internal fun RoadPlan.pins(): List<Point> = if (choosing || adding) (stops + listOfNotNull(destination)).map { it.point } else emptyList()

/** The routes offered and not selected, drawn muted on the map. */
internal fun RoadPlan.otherLines(): List<List<Point>> =
    if (choosing) choices.filterIndexed { index, _ -> lookedAt != null || index != selected }.map { it.line } else emptyList()

/** The line on the map: the route open or, while choosing, the one looked at or selected. */
internal fun UiState.shownLine() = if (plan.choosing) (plan.lookedAt?.choice ?: plan.chosen)?.line.orEmpty() else route?.line.orEmpty()
