package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedPlace
import app.drawnway.core.keepOffZones
import app.drawnway.nav.RoadAnswer
import app.drawnway.nav.RoadProblem
import app.drawnway.nav.RoadService
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** Below the ids of the roads found closed, and as far from those of the kept list. */
private const val FIRST_ZONE_ID = 4_000_000_000u
private const val LAST_ZONE_ID = FIRST_ZONE_ID + 1_000u

/** A zone a brought route is to go around on this trip only: tomorrow the plate may enter it again. */
data class ZoneOff(
    val name: String,
    val outline: List<Point>,
)

/** The zones as areas of the list of what is refused, so that a way still running into one is told. */
internal fun zoneEntries(zones: List<ZoneOff>): List<RefusedEntry> =
    zones.mapIndexed { index, zone ->
        RefusedEntry(FIRST_ZONE_ID + index.toUInt(), zone.name, enabled = true, place = RefusedPlace.Area(zone.outline))
    }

/** Whether what a check found refused is one of [zoneEntries]. */
internal fun UInt?.isZone(): Boolean = this != null && this in FIRST_ZONE_ID..LAST_ZONE_ID

/** The state with one more zone to go around. */
internal fun UiState.withZoneOff(zone: PlateZone): UiState = copy(zonesOff = (zonesOff + ZoneOff(zone.name, zone.outline)).distinct())

/** Whether the open route is one the driver brought, which can be asked to go around a zone. */
internal fun UiState.canGoAroundZones(): Boolean =
    phase == Phase.Ready && route?.canBeChecked() == true && versions?.status != VersionStatus.Asking && !correctedBefore()

/** After a restart it is not known what was corrected, and starting over from the line as drawn would lose it. */
private fun UiState.correctedBefore(): Boolean = route?.corrected == true && versionsShown()?.recalled != false

/** Those of [zones] that no point of the request is in, which it can be kept out of. */
internal suspend fun zonesOutside(
    request: String,
    zones: List<List<Point>>,
    compute: CoroutineDispatcher,
): List<List<Point>> = withContext(compute) { zones.filter { keepOffZones(request, listOf(it)) != null } }

/** A way out of whole [zones]. The public service takes none this large, so the engine on the phone is asked. */
internal suspend fun RoadService.wayOff(
    request: String,
    zones: List<List<Point>>,
    compute: CoroutineDispatcher,
    bestOrder: Boolean = false,
): RoadAnswer {
    val off = withContext(compute) { keepOffZones(request, zones) } ?: return RoadAnswer(problem = RoadProblem.InsideZone)
    return routeOnDevice(off, bestOrder)
}
