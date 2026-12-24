package app.drawnway

import app.drawnway.core.ProblemKind
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RouteProblem
import kotlin.math.abs

private const val SAME_PROBLEM_M = 1.0
private const val FIELDS = 4

/** The same problem of the same route, found again. What is kept of an answer has its distances in whole meters. */
internal fun RouteProblem.isSameAs(other: RouteProblem): Boolean =
    kind == other.kind &&
        refused == other.refused &&
        abs(fromM - other.fromM) <= SAME_PROBLEM_M &&
        abs(toM - other.toM) <= SAME_PROBLEM_M

/** What the list and the route were when the driver answered. Either of them changing asks again. */
internal fun answerMark(
    route: LoadedRoute,
    refused: List<RefusedEntry>,
): Int = listOf(refused.filter { it.enabled }.sortedBy { it.id }.toString(), route.lengthMeters).hashCode()

/** The list a corrected line was made for. Kept beside it, so that a restart can tell an old one. */
internal fun listMark(refused: List<RefusedEntry>): Int =
    refused
        .filter { it.enabled }
        .sortedBy { it.id }
        .map { it.id to it.place }
        .toString()
        .hashCode()

/** Whether routes keep off the same places. Another name for one changes nothing on the line. */
internal fun List<RefusedEntry>.isSameListAs(other: List<RefusedEntry>): Boolean = this == other || listMark(this) == listMark(other)

/** The problems of a route the driver chose to drive as drawn. Kept beside the route. */
data class KeptAsDrawn(
    val mark: Int,
    val problems: List<Kept>,
) {
    data class Kept(
        val kind: ProblemKind,
        val refused: UInt?,
        val fromM: Double,
        val toM: Double,
    )

    private fun has(problem: RouteProblem): Boolean =
        problems.any {
            it.kind == problem.kind &&
                it.refused == problem.refused &&
                abs(it.fromM - problem.fromM) <= SAME_PROBLEM_M &&
                abs(it.toM - problem.toM) <= SAME_PROBLEM_M
        }

    /** Of [found], what has no answer yet. */
    internal fun unanswered(
        found: List<RouteProblem>,
        now: Int,
    ): List<RouteProblem> = if (mark == now) found.filterNot(::has) else found

    internal fun encode(): ByteArray =
        buildString {
            appendLine(mark)
            problems.forEach { appendLine("${it.kind.name} ${it.refused ?: "-"} ${it.fromM} ${it.toM}") }
        }.encodeToByteArray()

    companion object {
        /** [before] with [found] added, or [found] alone when what it was said of has changed. */
        internal fun adding(
            before: KeptAsDrawn?,
            mark: Int,
            found: List<RouteProblem>,
        ): KeptAsDrawn {
            val old = before?.takeIf { it.mark == mark }?.problems.orEmpty()
            return KeptAsDrawn(mark, (old + found.map { Kept(it.kind, it.refused, it.fromM, it.toM) }).distinct())
        }

        /** Null for what cannot be read, which only means that the driver is asked once more. */
        internal fun decode(bytes: ByteArray): KeptAsDrawn? {
            val lines = bytes.decodeToString().lines().filter { it.isNotBlank() }
            val mark = lines.firstOrNull()?.toIntOrNull() ?: return null
            return KeptAsDrawn(mark, lines.drop(1).mapNotNull(::kept))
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
    val asks = phase == Phase.Ready && open.canBeChecked() && !open.corrected
    if (!asks || versionsShown() != null) return emptyList()
    val known = routeCheck.of(open)
    val forbidden = known.problems.toBeRecalculated()
    val others = known.problems - forbidden
    val left = known.asDrawn?.unanswered(others, answerMark(open, refused)) ?: others
    val asked = forbidden + if (preferences.askToRecalculate) left else emptyList()
    return known.problems.filter { it in asked }
}

/** Where the law lets no car through. Not the driver's to keep, unlike a street on their own list. */
internal val RouteProblem.isForbidden: Boolean get() = kind == ProblemKind.WRONG_WAY || kind == ProblemKind.NOT_FOR_CARS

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
    val open = route?.takeIf { it.canBeChecked() } ?: return Forbidden.None
    if (problemsOnMap().none { it.isForbidden }) return Forbidden.None
    if (open.corrected) return Forbidden.Remains
    return when (versionsShown()?.status) {
        null, VersionStatus.Asking -> Forbidden.First
        VersionStatus.Ready -> Forbidden.Choose
        VersionStatus.TooMany, VersionStatus.Failed -> Forbidden.Unsolved
        VersionStatus.NoneFound -> Forbidden.Remains
    }
}
