package app.drawnway

import android.app.Activity
import app.drawnway.core.CoreException
import app.drawnway.core.Point
import app.drawnway.core.roadChoices
import app.drawnway.core.roadRouteRequest
import app.drawnway.nav.herePoint
import app.drawnway.ui.PlannedActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToLong

/** The pace a saved route is timed at, which has no estimate of its own: about 30 km/h. */
private const val ROUTE_PACE_MPS = 8.33

/** A saved place or route a drive can be planned to. */
data class PlanTarget(
    val title: String,
    val point: Point? = null,
    val routeId: String? = null,
    /** How long the drive is thought to take, when that is known without asking anyone. */
    val driveSeconds: Long? = null,
)

/** The saved places and routes, as what a drive can be planned to. A route with no name is left out. */
internal fun planTargets(state: UiState): List<PlanTarget> {
    val places = state.places.map { PlanTarget(it.name ?: placeText(it.point), point = it.point) }
    val routes =
        state.ownRoutes.mapNotNull { route ->
            route.title?.let { PlanTarget(it, routeId = route.id, driveSeconds = (route.lengthMeters / ROUTE_PACE_MPS).roundToLong()) }
        }
    return places + routes
}

/** What the planned drives need that only the app around them has. */
internal fun plannedActions(
    activity: Activity,
    session: DriveSession,
): PlannedActions =
    PlannedActions(
        plans = session.planned.plans,
        add = session.planned::add,
        delete = session.planned::delete,
        makeRoom = {
            session.roadTrips.giveUp()
            session.closeRoute()
        },
        targets = { planTargets(session.state.value) },
        driveSeconds = { point -> driveSeconds(activity, session, point) },
        find = { text -> session.roads.find(text, null) },
        events = { withContext(Dispatchers.IO) { readEvents(activity.contentResolver, System.currentTimeMillis()) } },
    )

/** How long the route service takes the drive from here to [to] to be. Null when it gives nothing. */
private suspend fun driveSeconds(
    activity: Activity,
    session: DriveSession,
    to: Point,
): Long? {
    val from = herePoint(activity) ?: return null
    val options = session.state.value.preferences.routeOptions
    return try {
        val request = roadRouteRequest(from, null, emptyList(), to, options, emptyList(), emptyList())
        session.roadService.route(request).bytes?.let { bytes ->
            withContext(Dispatchers.Default) {
                roadChoices(bytes.direct(), "", emptyList(), emptyList(), options)
                    .firstOrNull()
                    ?.timeS
                    ?.takeIf { it > 0.0 }
                    ?.roundToLong()
            }
        }
    } catch (_: CoreException) {
        null
    }
}
