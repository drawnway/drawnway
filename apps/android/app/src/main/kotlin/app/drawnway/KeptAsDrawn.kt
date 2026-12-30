package app.drawnway

import app.drawnway.core.ProblemKind
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RouteProblem
import app.drawnway.core.WarnedStretch
import kotlin.math.abs

private const val SAME_PROBLEM_M = 1.0
private const val FIELDS = 4
private const val RULES_MARK = "map "

/** The same problem of the same route, found again. What is kept of an answer has its distances in whole meters. */
internal fun RouteProblem.isSameAs(other: RouteProblem): Boolean =
    KeptAsDrawn.Kept(other.kind, other.refused, other.fromM, other.toM).isAbout(this)

/** What the list near the route and the route were when the driver answered. Either of them changing asks again. */
internal fun answerMark(
    route: LoadedRoute,
    refused: List<RefusedEntry>,
): Int =
    listOf(
        refused
            .filter { it.enabled }
            .near(route.line)
            .sortedBy { it.id }
            .toString(),
        route.lengthMeters,
    ).hashCode()

/** The problems of a route the driver chose to drive as drawn. Kept beside the route. */
data class KeptAsDrawn(
    val mark: Int,
    val problems: List<Kept>,
    /** What the core wrote of the banned turns and limits of size of the map, to have them with no network. */
    val rules: String? = null,
) {
    data class Kept(
        val kind: ProblemKind,
        val refused: UInt?,
        val fromM: Double,
        val toM: Double,
    ) {
        internal fun isAbout(problem: RouteProblem): Boolean =
            kind == problem.kind &&
                refused == problem.refused &&
                abs(fromM - problem.fromM) <= SAME_PROBLEM_M &&
                abs(toM - problem.toM) <= SAME_PROBLEM_M
    }

    private fun has(problem: RouteProblem): Boolean = problems.any { it.isAbout(problem) }

    /** Of [found], what has no answer yet. */
    internal fun unanswered(
        found: List<RouteProblem>,
        now: Int,
    ): List<RouteProblem> = if (mark == now) found.filterNot(::has) else found

    internal fun encode(): ByteArray =
        buildString {
            appendLine(mark)
            problems.forEach { appendLine("${it.kind.name} ${it.refused ?: "-"} ${it.fromM} ${it.toM}") }
            rules?.lineSequence()?.filter { it.isNotEmpty() }?.forEach { appendLine(RULES_MARK + it) }
        }.encodeToByteArray()

    companion object {
        /** [before] with [found] added, or [found] alone when what it was said of has changed. */
        internal fun adding(
            before: KeptAsDrawn?,
            mark: Int,
            found: List<RouteProblem>,
        ): KeptAsDrawn {
            val old = before?.takeIf { it.mark == mark }?.problems.orEmpty()
            return KeptAsDrawn(mark, (old + found.map { Kept(it.kind, it.refused, it.fromM, it.toM) }).distinct(), before?.rules)
        }

        /** Null for what cannot be read, which only means that the driver is asked once more. */
        internal fun decode(bytes: ByteArray): KeptAsDrawn? {
            val lines = bytes.decodeToString().lines().filter { it.isNotBlank() }
            val mark = lines.firstOrNull()?.toIntOrNull() ?: return null
            val (rules, answers) = lines.drop(1).partition { it.startsWith(RULES_MARK) }
            val map = rules.joinToString("\n") { it.removePrefix(RULES_MARK) }.takeIf { it.isNotEmpty() }
            return KeptAsDrawn(mark, answers.mapNotNull(::kept), map)
        }

        private fun kept(line: String): Kept? {
            val fields = line.split(' ')
            if (fields.size != FIELDS) return null
            val kind = ProblemKind.entries.firstOrNull { it.name == fields[0] }
            val fromM = fields[2].toDoubleOrNull()
            val toM = fields[3].toDoubleOrNull()
            return if (kind == null || fromM == null || toM == null) null else Kept(kind, fields[1].toUIntOrNull(), fromM, toM)
        }
    }
}

/** What the driver is asked about on the preview. Empty when there is no question. */
internal fun UiState.question(): List<RouteProblem> {
    val open = route ?: return emptyList()
    val known = routeCheck.of(open)
    val asks = phase == Phase.Ready && known.isAskedAbout(open) && !open.corrected
    if (!asks || versionsShown() != null) return emptyList()
    val forbidden = known.problems.toBeRecalculated()
    val others = known.problems - forbidden
    val left = known.asDrawn?.unanswered(others, answerMark(open, refused)) ?: others
    // A vehicle that may not fit is asked about also with the questions turned off.
    val asked = forbidden + left.filter { preferences.askToRecalculate || it.isOfSize }
    return known.problems.filter { it in asked }
}

/**
 * Whether the driver is asked about what was found on [route]. Its own roads a calculated route
 * follows, but one opened again on another day may run along a street that is closed by then.
 */
internal fun RouteCheckState.isAskedAbout(route: LoadedRoute): Boolean =
    route.canBeChecked() || problems.any { it.kind == ProblemKind.CLOSED_NOW }

/** Where the law lets no car through. Not the driver's to keep, unlike a street on their own list. */
internal val RouteProblem.isForbidden: Boolean
    get() =
        when (kind) {
            ProblemKind.WRONG_WAY,
            ProblemKind.NOT_FOR_CARS,
            ProblemKind.BANNED_TURN,
            ProblemKind.CLOSED_NOW,
            -> true

            ProblemKind.NO_ROAD,
            ProblemKind.LOW_BRIDGE,
            ProblemKind.NARROW_ROAD,
            ProblemKind.WEAK_ROAD,
            ProblemKind.REFUSED_STREET,
            ProblemKind.REFUSED_SPOT,
            ProblemKind.REFUSED_AREA,
            -> false
        }

/** A limit of the map the vehicle does not meet. The map can be wrong, so the driver may keep the route. */
private val RouteProblem.isOfSize: Boolean
    get() = kind == ProblemKind.LOW_BRIDGE || kind == ProblemKind.NARROW_ROAD || kind == ProblemKind.WEAK_ROAD

/**
 * The stretches to say before they are reached, for the route of a load: whatever is on the line the
 * driver drives, but for what they let through on this trip.
 */
internal fun UiState.warned(): Pair<ULong, List<WarnedStretch>> {
    val load = route?.load ?: 0uL
    val wanted = preferences.keptWarnings && (phase == Phase.Ready || phase == Phase.Driving)
    val problems = if (wanted) problemsOnMap().filterNot { it.refused in lifted } else emptyList()
    return load to problems.map { WarnedStretch(it.fromM, it.toM, it.kind) }
}

/** Stretches closer than this are one piece of trouble: there is no road to join between them. */
private const val JOINED_M = 60.0

/**
 * The forbidden stretches, with those that have no road right beside them. A way around that
 * had to come back to the line where it lies on no road could not be found.
 */
internal fun List<RouteProblem>.toBeRecalculated(): Set<RouteProblem> {
    val found = filterTo(LinkedHashSet()) { it.isForbidden }
    if (found.isEmpty()) return found
    val inOrder = filter { it.isForbidden || it.kind == ProblemKind.NO_ROAD }.sortedBy { it.fromM }
    // Forwards and then backwards, so that a chain of them is taken whole.
    val pairs = inOrder.zipWithNext().filter { (one, next) -> next.fromM - one.toM <= JOINED_M }
    pairs.forEach { (one, next) -> if (one in found) found += next }
    pairs.asReversed().forEach { (one, next) -> if (next in found) found += one }
    return found
}

/** What a forbidden stretch means for setting off. */
internal enum class Forbidden {
    None,

    /** A way around may be had: the trip waits for it. */
    First,

    /** The corrected line is there and the one as drawn is chosen: the trip waits for the other choice. */
    Choose,

    /** A way around could not be asked for, with no network or no answer. The driver is told and may go. */
    Unsolved,

    /** There is no way around. The driver is told and may go. */
    Remains,
}

/** Whether the line that is open enters a forbidden stretch, and whether that can be helped. */
internal fun UiState.forbidden(): Forbidden {
    val open = route?.takeIf { routeCheck.of(it).isAskedAbout(it) } ?: return Forbidden.None
    if (problemsOnMap().none { it.isForbidden }) return Forbidden.None
    if (open.corrected) return Forbidden.Remains
    return when (versionsShown()?.status) {
        null, VersionStatus.Asking -> Forbidden.First
        VersionStatus.Ready -> Forbidden.Choose
        VersionStatus.TooMany, VersionStatus.Failed -> Forbidden.Unsolved
        VersionStatus.NoneFound -> Forbidden.Remains
    }
}

/** Whether the trip may start. While another way is asked for it would be on the old one, and the answer lost. */
internal fun UiState.mayStart(): Boolean = !findingRoad && forbidden().let { it != Forbidden.First && it != Forbidden.Choose }
