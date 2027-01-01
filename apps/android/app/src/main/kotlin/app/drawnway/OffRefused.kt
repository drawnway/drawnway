package app.drawnway

import android.util.Log
import app.drawnway.core.CoreException
import app.drawnway.core.Point
import app.drawnway.core.ProblemKind
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedException
import app.drawnway.core.RefusedPlace
import app.drawnway.core.RoadChoice
import app.drawnway.core.RouteProblem
import app.drawnway.core.keepOffPassed
import app.drawnway.core.keepOffRefused
import app.drawnway.core.routeCheckKept
import app.drawnway.nav.RoadAnswer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAG = "OffRefused"

/** A step east of a place, about 2 m: a line to ask whether the place itself is refused. */
private const val PLACE_STEP_DEG = 0.00002

/** The most requests one question makes while the routes still go past a refused spot. */
private const val MAX_SPOT_ROUNDS = 3

/** A refused place a route runs into, to be named to the driver. */
data class Entered(
    val kind: ProblemKind,
    val name: String? = null,
    /** Its entry in the list, to be named as the list names it when it has no name of its own. */
    val refused: UInt? = null,
)

/**
 * Keeps road requests off what the driver refuses, and says what an answer still runs into. Only
 * spots and areas can be looked for by the line alone: a street needs the names of the roads, which
 * come with a [RoadChoice].
 */
internal class OffRefused(
    /** The entries in force now. */
    private val refused: () -> List<RefusedEntry>,
    private val keep: (String, List<RefusedEntry>) -> String = ::keepOffRefused,
    private val find: (ByteArray, List<RefusedEntry>) -> List<RouteProblem> = { gpx, entries ->
        routeCheckKept(gpx.direct(), false, null, entries).problems
    },
    private val passed: (String, ByteArray, List<RefusedEntry>) -> String? = { body, answer, entries ->
        keepOffPassed(body, answer.direct(), entries)
    },
    /** Where answers are read: up to megabytes, not for the main thread. */
    private val compute: CoroutineDispatcher = Dispatchers.Default,
) {
    /** Whether anything is refused now. */
    val keepsOff: Boolean
        get() = refused().isNotEmpty()

    /** [body], a route request, with what is refused left out of the route. */
    fun off(body: String): String {
        val entries = refused()
        if (entries.isEmpty()) return body
        return try {
            keep(body, entries)
        } catch (e: RefusedException) {
            // The answer is still checked, and what it enters is named.
            Log.w(TAG, "A request goes without the list (${e.javaClass.simpleName})")
            body
        }
    }

    /**
     * The answer to [request], asked again while a route goes past a refused spot on a road that is
     * still open: the service closes only the road nearest a spot, and an avenue has two. An answer
     * with no way in it does not take the place of one that has.
     */
    suspend fun route(
        request: String,
        rounds: Int = MAX_SPOT_ROUNDS,
        ask: suspend (String) -> RoadAnswer,
    ): RoadAnswer {
        val answer = ask(request)
        val bytes = answer.bytes
        val closer = if (bytes == null || rounds <= 1) null else withContext(compute) { offPassed(request, bytes) }
        return closer?.let { route(it, rounds - 1, ask) }?.takeIf { it.bytes != null } ?: answer
    }

    private fun offPassed(
        request: String,
        answer: ByteArray,
    ): String? {
        val entries = refused().filter { it.place is RefusedPlace.Spot }
        if (entries.isEmpty()) return null
        return try {
            passed(request, answer, entries)
        } catch (e: RefusedException) {
            Log.w(TAG, "An answer could not be held against the list (${e.javaClass.simpleName})")
            null
        }
    }

    /** What the route of this file runs into. */
    fun entered(gpx: ByteArray): List<Entered> = named(stretches(gpx))

    fun entered(choice: RoadChoice): List<Entered> = named(stretches(choice))

    /** What was found a while ago can be refused no more: its hours ended, or it was taken off the list. */
    fun named(problems: List<RouteProblem>): List<Entered> {
        val names = refused().associate { it.id to it.name }
        return problems.filter { it.refused in names }.map { Entered(it.kind, names[it.refused] ?: it.road, it.refused) }.distinct()
    }

    /** The same of a calculated route, with the parts of streets too. */
    fun stretches(choice: RoadChoice): List<RouteProblem> {
        val inForce = refused().map { it.id }.toSet()
        return stretches(choice.gpx) + choice.refusedParts.filter { it.refused in inForce }
    }

    /** The parts of the route of this file on what is refused, to be marked on the map. */
    fun stretches(gpx: ByteArray): List<RouteProblem> {
        val entries = refused()
        if (entries.isEmpty()) return emptyList()
        return try {
            find(gpx, entries).filter { it.refused != null }
        } catch (e: CoreException) {
            Log.w(TAG, "A way could not be held against the list (${e.javaClass.simpleName})")
            emptyList()
        }
    }

    fun entered(line: List<Point>): List<Entered> = if (line.size < 2) emptyList() else entered(drawnGpx("way", line))

    /** Which of [places], where a route starts, stops or ends, are refused themselves. */
    fun at(places: List<Point>): List<Entered> = places.flatMap { entered(listOf(it, Point(it.lat, it.lng + PLACE_STEP_DEG))) }.distinct()
}
