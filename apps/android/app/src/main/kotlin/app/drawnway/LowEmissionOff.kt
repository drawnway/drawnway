package app.drawnway

import android.util.Log
import app.drawnway.core.CoreException
import app.drawnway.core.EmissionZone
import app.drawnway.core.Point
import app.drawnway.core.RoadChoice
import app.drawnway.core.emissionZones
import app.drawnway.core.emissionZonesQuery
import app.drawnway.nav.RoadService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

private const val TAG = "LowEmissionOff"

/** A way around one zone may lead into the next one: that is looked at once more, and no further. */
private const val EMISSION_ROUNDS = 2

/**
 * Finds the low emission zones that the routes offered enter, for the driver who chose to stay
 * out of them. Not while driving: the new way must not wait for a map service.
 */
internal class LowEmissionOff(
    private val state: StateFlow<UiState>,
    private val service: RoadService,
    private val compute: CoroutineDispatcher,
) {
    /** The last answer of the map, which also covers other ways between the same places. */
    private var known: ByteArray? = null

    val wanted: Boolean
        get() = with(state.value) { preferences.avoidLowEmission && preferences.onlineLookups && phase != Phase.Driving }

    /** The zones [choices] enter on a trip to [places]. Null when the map could not be asked. */
    suspend fun entered(
        choices: List<RoadChoice>,
        places: List<Point> = emptyList(),
    ): List<EmissionZone>? {
        known = null
        val routes = choices.map { it.gpx }
        return read {
            val query = withContext(compute) { emissionZonesQuery(routes) }
            known = query?.let { service.beside(it).bytes }
            known?.let { withContext(compute) { emissionZones(routes, it.direct(), places) } }
        }
    }

    /** Those of [choices] that enter none of the zones of the last answer. */
    suspend fun clearOf(choices: List<RoadChoice>): List<RoadChoice> {
        val answer = known?.takeIf { wanted } ?: return choices
        val zones = read { withContext(compute) { emissionZones(choices.map { it.gpx }, answer.direct(), emptyList()) } }
        return if (zones == null) choices else choices.outside(zones)
    }

    /**
     * Those of [choices] that enter no zone, asked of the map again: they may go beyond what it answered
     * about. None when it does not answer, as nobody would be told that they were not looked at.
     */
    suspend fun stillClearOf(choices: List<RoadChoice>): List<RoadChoice> {
        if (!wanted || choices.isEmpty()) return choices
        return choices.surelyOutside(entered(choices))
    }

    private suspend fun read(zones: suspend () -> List<EmissionZone>?): List<EmissionZone>? =
        try {
            zones()
        } catch (e: CoreException) {
            Log.w(TAG, "The low emission zones around a route cannot be read", e)
            null
        }
}

/** Those outside [zones], none when the zones are not known. */
internal fun List<RoadChoice>.surelyOutside(zones: List<EmissionZone>?): List<RoadChoice> = zones?.let(::outside).orEmpty()

/** Those that enter none of [zones] that can be gone around. */
private fun List<RoadChoice>.outside(zones: List<EmissionZone>): List<RoadChoice> {
    val inside = zones.filter { it.avoidable }.flatMap { it.routes }.toSet()
    return filterIndexed { index, _ -> index.toUInt() !in inside }
}

/**
 * [answer] with only the routes that stay out of low emission zones. When all of them enter one,
 * [around] is asked for others, out of the zones by their boundaries. A zone the trip begins or
 * ends in is entered whatever the way, so only those [apart] from its places are kept off. With
 * no such route the first ones are given, and [PlanAnswer.Routes.notice] says why.
 */
internal suspend fun offEmissionZones(
    answer: PlanAnswer.Routes,
    entered: suspend (List<RoadChoice>) -> List<EmissionZone>?,
    apart: suspend (List<List<Point>>) -> List<List<Point>>,
    rounds: Int = EMISSION_ROUNDS,
    around: suspend (List<List<Point>>) -> PlanAnswer,
): PlanAnswer.Routes {
    val zones = entered(answer.choices) ?: return answer.with(notice = Problem.LowEmissionUnknown)
    val clear = answer.choices.outside(zones)
    return when {
        zones.isEmpty() -> answer

        // One the trip begins or ends in is entered by every way, and says nothing of the others.
        clear.isNotEmpty() -> answer.with(choices = clear, notice = Problem.LowEmissionInside.takeIf { zones.any { !it.avoidable } })

        rounds == 0 -> answer.with(notice = Problem.LowEmissionNoWay)

        else -> askedAround(answer, zones, apart, around) { offEmissionZones(it, entered, apart, rounds - 1, around) }
    }
}

private suspend fun askedAround(
    answer: PlanAnswer.Routes,
    zones: List<EmissionZone>,
    apart: suspend (List<List<Point>>) -> List<List<Point>>,
    around: suspend (List<List<Point>>) -> PlanAnswer,
    checked: suspend (PlanAnswer.Routes) -> PlanAnswer.Routes,
): PlanAnswer.Routes {
    // One whose boundary cannot be told cannot be gone around, which matters only when it could be.
    if (zones.any { it.outlines.isEmpty() && it.avoidable }) return answer.with(notice = Problem.LowEmissionNoWay)
    val off = apart(answer.lowEmission + zones.flatMap { it.outlines })
    // Nothing more to keep off than before: what is still entered holds a place of the trip.
    val other = if (off.size <= answer.lowEmission.size) PlanAnswer.Failed(Problem.InsideZone) else around(off)
    return when (other) {
        is PlanAnswer.Routes -> checked(other.with(lowEmission = off))
        is PlanAnswer.Failed -> answer.with(notice = noticeOf(other.problem))
    }
}

private fun noticeOf(problem: Problem): Problem =
    when (problem) {
        Problem.InsideZone -> Problem.LowEmissionInside
        Problem.ZoneNeedsRegion -> Problem.LowEmissionNeedsRegion
        else -> Problem.LowEmissionNoWay
    }
