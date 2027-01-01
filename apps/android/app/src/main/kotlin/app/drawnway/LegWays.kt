package app.drawnway

import android.util.Log
import app.drawnway.core.CoreException
import app.drawnway.core.Point
import app.drawnway.core.roadLegWays
import app.drawnway.core.roadLegWaysRequest
import app.drawnway.core.spotsToAvoid
import app.drawnway.nav.RoadProblem
import app.drawnway.nav.RoadService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlin.math.abs

private const val TAG = "LegWays"

/** About a meter. */
private const val SAME_POINT_DEG = 1e-5

/** The ways to drive one leg of a drawing. They are of the leg [leg] and of no other. */
internal data class LegWays(
    val leg: Int,
    /** Null while they are asked for, and empty when there are none to be had. */
    val ways: List<SolvedLeg>? = null,
    /** The one the line runs along, when it is one of these. */
    val chosen: Int? = null,
    /** The service did not answer, which says nothing of the ways there are. */
    val failed: Boolean = false,
)

/** The leg that starts at the point [index], when its road can be changed for another. */
private fun Drawing.roadAt(index: Int): DrawnLeg.Road? = (trace.legs.getOrNull(index) as? DrawnLeg.Road)?.takeUnless { it.locked }

internal fun Drawing.hasRoadAt(index: Int): Boolean = roadAt(index) != null

/** The ways of the leg that starts at the point [index]. */
internal fun Drawing.waysAt(index: Int): LegWays? = ways?.takeIf { it.leg == roadAt(index)?.id }

/** Asks for the ways of the leg at [index]. Nothing is asked for one that is no road. */
internal fun Drawing.askingWays(index: Int): Pair<Drawing, LegRequest>? =
    roadAt(index)?.let { leg ->
        copy(ways = LegWays(leg.id)) to LegRequest(leg.id, trace.points[index], trace.points[index + 1])
    }

/** Takes the ways of the leg [id]. An answer for a leg nobody asks about any more changes nothing. */
internal fun Drawing.withWays(
    id: Int,
    /** Null when the service did not answer. */
    found: List<SolvedLeg>?,
): Drawing {
    val asked = ways?.takeIf { it.leg == id } ?: return this
    if (found == null) return copy(ways = asked.copy(ways = emptyList(), failed = true))
    val line = trace.legs.firstNotNullOfOrNull { leg -> (leg as? DrawnLeg.Road)?.takeIf { it.id == id }?.line }.orEmpty()
    // One way alone is most often the one already drawn.
    val offered = if (found.size == 1 && found.first().line.isSameAs(line)) emptyList() else found
    return copy(ways = asked.copy(ways = offered, chosen = offered.indexOfFirst { it.line.isSameAs(line) }.takeIf { it >= 0 }))
}

/** A line read back from its file differs in the last digits. */
private fun List<Point>.isSameAs(other: List<Point>): Boolean =
    size == other.size &&
        zip(other).all { (one, its) -> abs(one.lat - its.lat) < SAME_POINT_DEG && abs(one.lng - its.lng) < SAME_POINT_DEG }

/** Runs the leg at [index] along the way [choice]. No other leg is touched, and it can be undone. */
internal fun Drawing.takingWay(
    index: Int,
    choice: Int,
): Drawing {
    val offered = waysAt(index) ?: return this
    val way = offered.ways?.getOrNull(choice) ?: return this
    val legs = trace.legs.mapIndexed { at, leg -> if (at == index) DrawnLeg.Road(nextLeg, way.line, seconds = way.seconds) else leg }
    return changed(trace.copy(legs = legs), made = 1, select = selected).copy(ways = offered.copy(leg = nextLeg, chosen = choice))
}

/** Asks the route service for the ways to drive one leg, off all the driver refuses. Null when there is no answer. */
internal fun legWays(
    state: StateFlow<UiState>,
    service: RoadService,
    offRefused: OffRefused,
    compute: CoroutineDispatcher,
): suspend (LegRequest) -> List<SolvedLeg>? =
    { leg ->
        try {
            val now = state.value
            val refused = now.refusedNow()
            val way = listOf(leg.from, leg.to)
            val avoided = spotsToAvoid(emptyList(), refused.spots().map { it.point }, way)
            val away = streetsNear(refused.wholeStreets(), emptyList(), way)
            val request = roadLegWaysRequest(leg.from, leg.to, now.preferences.routeOptions, avoided, away)
            val answer = offRefused.route(offRefused.off(request)) { service.route(it) }
            val found = withContext(compute) { answer.bytes?.let { roadLegWays(it.direct()) } }
            // No way around what is refused is an answer too.
            found.orEmpty().map { SolvedLeg(it.line, it.timeS) }.takeIf { found != null || answer.problem.isAnswer() }
        } catch (e: CoreException) {
            // The class only: the message can hold the points asked about.
            Log.w(TAG, "The ways of a leg could not be read (${e.javaClass.simpleName})")
            null
        }
    }

/** Whether the router did answer, with no way to give. */
internal fun RoadProblem?.isAnswer(): Boolean = this == RoadProblem.NoWay || this == RoadProblem.NoRoad
