package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedPlace
import app.drawnway.core.RouteCorrection
import app.drawnway.core.RouteCorrectionAnswer
import app.drawnway.core.RouteProblem
import app.drawnway.nav.RoadAnswer
import app.drawnway.nav.RoadProblem
import kotlinx.coroutines.delay

/** The routing service asks for no more than a request a second. */
internal const val BETWEEN_CORRECTIONS_MS = 1_000L

/** How far the correction of a route got. */
enum class VersionStatus { Asking, Ready, NoneFound, TooMany, Failed }

/**
 * What came of the driver's yes, for one route, direction and list. Which version is chosen is
 * [LoadedRoute.corrected] of the open route.
 */
data class RouteVersions(
    val routeId: String,
    val reversed: Boolean,
    val refused: List<RefusedEntry>,
    val status: VersionStatus,
    /** The stretches the driver accepted to have recalculated. */
    val asked: List<RouteProblem>,
    /** What was found and left as drawn. */
    val declined: List<RouteProblem> = emptyList(),
    /** Of [asked], what has no way around. */
    val noWayAround: List<RouteProblem> = emptyList(),
    /** What the check of the corrected line still finds, in its distances. */
    val left: List<RouteProblem> = emptyList(),
    val failure: CheckFailure? = null,
) {
    fun isFor(
        route: LoadedRoute?,
        entries: List<RefusedEntry>,
    ): Boolean = route != null && route.id == routeId && route.reversed == reversed && refused == entries

    /** What the check found on the line as drawn. */
    val found: List<RouteProblem> get() = asked + declined

    /** What the corrected version goes around. */
    val avoided: List<RouteProblem> get() = asked.filterNot { found -> noWayAround.any(found::isSameAs) }

    /** What the driver asked to have out of the way and is still in it. */
    val stillThere: List<RouteProblem>
        get() = noWayAround + left.filterNot { found -> (noWayAround + declined).any { found.isAlike(it) } }

    internal fun failed(why: CheckFailure): RouteVersions = copy(status = VersionStatus.Failed, failure = why)
}

/** The same trouble, whatever the distance: a corrected line measures it anew. */
private fun RouteProblem.isAlike(other: RouteProblem): Boolean = kind == other.kind && refused == other.refused && road == other.road

/** The versions of the open route, when they are of it and of the list as it is. */
internal fun UiState.versionsShown(): RouteVersions? = versions?.takeIf { it.isFor(route, refusedNow()) }

/** The stretches to mark: of a corrected line, those it changed and those it could not. */
internal fun UiState.problemsOnMap(): List<RouteProblem> {
    val shown = versionsShown()
    return if (shown != null && route?.corrected == true) shown.asked + shown.left else routeCheck.of(route).problems
}

/** How asking for the corrections ended. */
internal sealed interface Turns {
    class All(
        val answers: List<RouteCorrectionAnswer>,
    ) : Turns

    class Failed(
        val problem: RoadProblem?,
    ) : Turns

    /** Nobody waits for them any more. */
    data object Dropped : Turns
}

/**
 * Asks for the stretches one after the other, a second apart. A stretch with no way is an answer;
 * any other failure ends it, and nothing is made of the rest.
 */
internal suspend fun askInTurn(
    asked: List<RouteCorrection>,
    wanted: () -> Boolean,
    ask: suspend (String) -> RoadAnswer,
): Turns {
    val answers = ArrayList<RouteCorrectionAnswer>(asked.size)
    val left = asked.iterator()
    var ended: Turns? = null
    while (ended == null && left.hasNext()) {
        if (answers.isNotEmpty()) delay(BETWEEN_CORRECTIONS_MS)
        if (wanted()) {
            val one = left.next()
            val answer = ask(one.request)
            if (answer.bytes == null && answer.problem != RoadProblem.NoWay) ended = Turns.Failed(answer.problem)
            answers += RouteCorrectionAnswer(one.fromM, one.toM, answer.bytes)
        } else {
            ended = Turns.Dropped
        }
    }
    return ended ?: if (wanted()) Turns.All(answers) else Turns.Dropped
}

/** What tells when what was lifted for a trip ends. */
internal data class TripSubject(
    val driving: Boolean,
    /** Nothing is open and nothing is being planned. */
    val nothing: Boolean,
    /** The open route, unless it is a calculated one: asked for again, that one is another file of the same trip. */
    val drawnRoute: String?,
)

internal fun UiState.tripSubject(): TripSubject =
    TripSubject(
        driving = phase == Phase.Driving,
        nothing = phase == Phase.Idle && route == null && plan.destination == null && !findingRoad,
        drawnRoute = route?.takeUnless { it.calculated }?.id,
    )

/** Whether the trip [before] is over in [now]: driven to its end, put away, or another route opened. */
internal fun tripEnded(
    before: TripSubject,
    now: TripSubject,
): Boolean =
    (before.driving && !now.driving) ||
        now.nothing ||
        (before.drawnRoute != null && now.drawnRoute != null && before.drawnRoute != now.drawnRoute)

/** The places of an entry, to tell how near a route it is. */
private fun RefusedPlace.points(): List<Point> =
    when (this) {
        is RefusedPlace.Spot -> listOf(point)
        is RefusedPlace.Street -> stretch ?: points
        is RefusedPlace.Area -> corners
    }

/**
 * The entries to name on the preview: those the line enters, those lifted, and those near [way],
 * the places a calculated route goes through, which its requests keep off.
 */
internal fun UiState.avoidedHere(
    way: List<Point>,
    entered: Set<UInt>,
): List<RefusedEntry> {
    val corridorM = corridorOf(way)
    return refused.filter { entry ->
        entry.enabled &&
            (entry.id in lifted || entry.id in entered || entry.place.points().any { nearestOnLine(way, it, corridorM) != null })
    }
}
