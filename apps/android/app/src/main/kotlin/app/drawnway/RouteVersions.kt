package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.ProblemKind
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedPlace
import app.drawnway.core.RouteCheck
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
    /** Of [asked], what was past the number of stretches a correction looks at. */
    val notAsked: List<RouteProblem> = emptyList(),
    /** What the check of the corrected line still finds, in its distances. */
    val left: List<RouteProblem> = emptyList(),
    val failure: CheckFailure? = null,
) {
    fun isFor(
        route: LoadedRoute?,
        entries: List<RefusedEntry>,
    ): Boolean = route != null && route.id == routeId && route.reversed == reversed && refused.isSameListAs(entries, route.line)

    /** Read back after a restart: the corrected line is there, what was asked of it is not known. */
    val recalled: Boolean get() = asked.isEmpty()

    /** Whether there is an outcome to tell stretch by stretch, beside which the check is not listed again. */
    val compared: Boolean get() = !recalled && (status == VersionStatus.Ready || status == VersionStatus.NoneFound)

    /** What the check found on the line as drawn. */
    val found: List<RouteProblem> get() = asked + declined

    /** What was replaced by another way, wholly or in part. */
    private val replaced: List<RouteProblem> get() = asked.filterNot { found -> (noWayAround + notAsked).any(found::isSameAs) }

    /** What the corrected version goes around and never enters. */
    val avoided: List<RouteProblem> get() = replaced.filterNot { found -> partly.any(found::isAlike) }

    /** What is left of a refused place the corrected version goes around only in part, in its distances. */
    val partly: List<RouteProblem>
        get() {
            val stays = noWayAround + notAsked + declined
            return left.filter { found -> found.refused != null && replaced.any(found::isAlike) && stays.none(found::isAlike) }
        }

    /** What the driver asked to have out of the way and is still in it. */
    val stillThere: List<RouteProblem>
        get() = noWayAround + left.filterNot { found -> (noWayAround + notAsked + declined + partly).any(found::isAlike) }

    /** With the roads closed now in place of those that were when the line was corrected. */
    internal fun atThisHour(
        route: LoadedRoute,
        check: RouteCheck,
    ): RouteVersions {
        if (!route.corrected || !check.hoursChecked) return this
        val closed = { found: RouteProblem -> found.kind == ProblemKind.CLOSED_NOW }
        return copy(left = (left.filterNot(closed) + check.problems.filter(closed)).sortedBy { it.fromM })
    }

    internal fun failed(why: CheckFailure): RouteVersions = copy(status = VersionStatus.Failed, failure = why)
}

/** The same trouble, whatever the distance: a corrected line measures it anew. */
private fun RouteProblem.isAlike(other: RouteProblem): Boolean = kind == other.kind && refused == other.refused && road == other.road

/** The versions of the open route, when they are of it and of the list as it is. */
internal fun UiState.versionsShown(): RouteVersions? = versions?.takeIf { it.isFor(route, refusedNow()) }

/** The stretches to mark. Of a corrected line only what is still on it: a warning beside what it goes around misleads. */
internal fun UiState.problemsOnMap(): List<RouteProblem> {
    // A way only looked at shows where it goes through what the driver avoids.
    plan.lookedAt?.let { return it.through }
    val shown = versionsShown()
    return if (shown != null && !shown.recalled && route?.corrected == true) shown.left else routeCheck.of(route).problems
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
        val one = left.next()
        val answer = if (wanted()) askOne(one, wanted, ask) else null
        if (answer == null) {
            ended = Turns.Dropped
        } else {
            if (answer.bytes == null && answer.problem != RoadProblem.NoWay) ended = Turns.Failed(answer.problem)
            answers += RouteCorrectionAnswer(one.fromM, one.toM, answer.bytes)
        }
    }
    return ended ?: if (wanted()) Turns.All(answers) else Turns.Dropped
}

/**
 * One stretch. With no way for the whole of what is refused, it is asked once more for leaving it at the
 * first chance. Null when nobody waits any more.
 */
private suspend fun askOne(
    one: RouteCorrection,
    wanted: () -> Boolean,
    ask: suspend (String) -> RoadAnswer,
): RoadAnswer? {
    val answer = ask(one.request)
    val partial = one.partialRequest
    if (answer.problem != RoadProblem.NoWay || partial == null) return answer
    delay(BETWEEN_CORRECTIONS_MS)
    return if (wanted()) ask(partial) else null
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
internal fun RefusedPlace.points(): List<Point> =
    when (this) {
        is RefusedPlace.Spot -> listOf(point)
        is RefusedPlace.Street -> stretch ?: points
        is RefusedPlace.Area -> corners
    }

private fun Point.awayFrom(
    way: List<Point>,
    reachM: Double,
): Double? = nearestOnLine(way, this, reachM)?.let { metersBetween(this, it) }

/**
 * The entries to name on the preview: those the line enters, those lifted, and those near [way],
 * the places a calculated route goes through, which its requests keep off. What the trip meets
 * comes first, and then the nearest.
 */
internal fun UiState.avoidedHere(
    way: List<Point>,
    entered: Set<UInt>,
): List<RefusedEntry> {
    val corridorM = corridorOf(way)
    return refused
        .filter { it.enabled }
        .mapNotNull { entry ->
            val met = entry.id in lifted || entry.id in entered
            val awayM =
                if (met) {
                    0.0
                } else {
                    entry.place
                        .points()
                        .mapNotNull { it.awayFrom(way, corridorM) }
                        .minOrNull()
                }
            awayM?.let { entry to it }
        }.sortedBy { it.second }
        .map { it.first }
}
