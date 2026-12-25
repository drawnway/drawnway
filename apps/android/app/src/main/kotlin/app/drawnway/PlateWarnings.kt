package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.Restrictions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** What the answer depends on. When none of it changes, the rules are not asked again. */
private data class PlateQuestion(
    /** Empty with no route, and for a trip straight to a place, which has no line. */
    val line: List<Point>,
    /** Null with no plate typed, or with the warning off. */
    val plate: String?,
    /** A rule may hold for some kinds of vehicle only. */
    val vehicle: PlateVehicle,
    /** The driver tapped Start, or the trip ended: the time is a new one. */
    val driving: Boolean,
)

private fun questionOf(state: UiState) =
    PlateQuestion(
        line =
            state.route
                ?.takeIf { it.toPlace == null }
                ?.line
                .orEmpty(),
        plate = state.preferences.watchedPlate,
        vehicle = state.preferences.plateVehicle,
        driving = state.phase == Phase.Driving,
    )

/** The cities with plate rules. [zones] is null when the rules could not be read. */
data class PlateCoverage(
    val zones: List<String>?,
)

/**
 * Keeps [UiState.plateNotice] in step with the open route, the plate and the vehicle. It watches
 * the state, so a change to any of them, and a trip started, are all seen from one place.
 */
internal class PlateWarnings(
    private val state: MutableStateFlow<UiState>,
    /** The rules file. Null when there is none. Never asked without a plate. */
    private val rules: suspend () -> ByteArray?,
    /** What the rules say of the loaded route for this plate, vehicle and time. Null when they cannot say. */
    private val check: suspend (ByteArray, String, PlateVehicle, Long) -> Restrictions?,
    private val wallClock: () -> Long,
    /** What the zones of the file are called. */
    private val names: suspend (ByteArray) -> List<String> = { emptyList() },
) {
    /** Runs until it is cancelled. */
    suspend fun watch() {
        state.map(::questionOf).distinctUntilChanged().collectLatest(::answer)
    }

    private suspend fun answer(question: PlateQuestion) {
        state.update { it.copy(plateNotice = null) }
        val notice = question.plate?.let { noticeFor(question.line, it, question.vehicle) }
        state.update { it.copy(plateNotice = notice) }
    }

    /** The rules are fetched also with no route open, so they are there before one is needed. */
    private suspend fun noticeFor(
        line: List<Point>,
        plate: String,
        vehicle: PlateVehicle,
    ): PlateNotice? {
        val bytes = rules()
        val coverage = PlateCoverage(bytes?.let { names(it) })
        state.update { it.copy(plateCoverage = coverage) }
        if (bytes == null || line.isEmpty()) return null
        return check(bytes, plate, vehicle, wallClock())?.let { plateNotice(line, it) }
    }
}
