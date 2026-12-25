package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.RouteHeights
import app.drawnway.core.Tolls
import app.drawnway.core.roadCrossingsRequest
import app.drawnway.core.roadUnlitCrossings
import app.drawnway.nav.RoadService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** What the services told of one route. Null where they did not, which is not zero. */
data class Looked(
    val crossings: Int? = null,
    val tolls: Tolls? = null,
    val climbMeters: Double? = null,
) {
    /** Nothing was answered: the services were not reached. */
    val isEmpty: Boolean get() = crossings == null && tolls == null && climbMeters == null
}

/** Asks for one route what the screens of a single route ask, with the same questions. */
internal class RouteLookups(
    private val service: RoadService,
    private val compute: CoroutineDispatcher,
    private val heights: suspend (List<Point>) -> RouteHeights?,
    private val tolls: suspend (List<Point>) -> Tolls?,
) {
    suspend fun of(
        route: RouteLine,
        countCrossings: Boolean,
    ): Looked =
        Looked(
            crossings = if (countCrossings) crossings(route.bytes) else null,
            tolls = tolls(route.points),
            climbMeters = heights(route.points)?.upM,
        )

    private suspend fun crossings(file: ByteArray): Int? {
        val files = listOf(file)
        val request = withContext(compute) { roadCrossingsRequest(files) }
        val answer = request?.let { service.match(it).bytes } ?: return null
        return withContext(compute) { roadUnlitCrossings(answer.direct(), files) }.firstOrNull()?.spots?.size
    }
}
