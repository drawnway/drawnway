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
    val asks = preferences.askToRecalculate && phase == Phase.Ready && open.canBeChecked() && !open.corrected
    if (!asks || versionsShown() != null) return emptyList()
    val known = routeCheck.of(open)
    return known.asDrawn?.unanswered(known.problems, answerMark(open, refused)) ?: known.problems
}
