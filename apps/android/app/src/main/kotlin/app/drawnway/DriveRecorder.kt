package app.drawnway

import android.util.Log
import app.drawnway.core.LocationFix
import app.drawnway.core.Point
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.math.cos
import kotlin.math.hypot

private const val TAG = "DriveRecorder"

/** One position a second for eleven hours. A longer trip is recorded up to here. */
private const val MAX_FIXES = 40_000

/** What is this near to where a drive began or ended is never shared. */
internal const val TRIM_M = 500.0
private const val METERS_PER_DEGREE = 111_320.0
private const val HALF_TURN = 180.0
private const val FULL_TURN = 360.0
private const val MILLIS = 1_000.0
private const val FIELDS = 6
private const val HEADER = "seconds,lat,lng,accuracy_m,speed_mps,bearing_deg"

/** A position as the phone gave it. The time only says how long after another one it came. */
internal data class RecordedFix(
    val seconds: Double,
    val point: Point,
    val accuracyM: Double,
    val speedMps: Double?,
    val bearingDeg: Double?,
) {
    fun line(): String =
        String.format(Locale.ROOT, "%.1f,%.6f,%.6f,%.1f,", seconds, point.lat, point.lng, accuracyM) +
            "${speedMps.short()},${bearingDeg.short()}"

    private fun Double?.short() = if (this == null) "" else String.format(Locale.ROOT, "%.1f", this)
}

private fun LocationFix.recorded() = RecordedFix(timeMs.toDouble() / MILLIS, Point(lat, lng), accuracyM, speedMps, bearingDeg)

/** A line of the recording. Null for one that was cut short, as the last one is when the app is closed. */
internal fun recordedFrom(line: String): RecordedFix? {
    val fields = line.split(',')
    val numbers = fields.map { it.toDoubleOrNull() }
    val first = numbers.take(FIELDS - 2).filterNotNull()
    if (fields.size != FIELDS || first.size != FIELDS - 2) return null
    val (seconds, lat, lng, accuracy) = first
    return RecordedFix(seconds, Point(lat, lng), accuracy, numbers[FIELDS - 2], numbers[FIELDS - 1])
}

/**
 * What of a drive may be shared: nothing near where it began or ended, also when it passed
 * there again on the way, and the time counted from the first position left.
 */
internal fun List<RecordedFix>.trimmed(): List<RecordedFix> {
    val ends = listOfNotNull(firstOrNull(), lastOrNull()).map { it.point }
    val left = filter { fix -> ends.none { it.metersTo(fix.point) < TRIM_M } }
    val start = left.firstOrNull()?.seconds ?: return emptyList()
    return left.map { it.copy(seconds = it.seconds - start) }
}

/** The file that is shared, which is also what the screen shows before. */
internal fun List<RecordedFix>.sharedText(): String = (listOf(HEADER) + map { it.line() }).joinToString("\n", postfix = "\n")

private fun Point.metersTo(other: Point): Double {
    val turned = ((other.lng - lng + HALF_TURN).mod(FULL_TURN) - HALF_TURN) * cos(Math.toRadians((lat + other.lat) / 2))
    return hypot(turned, other.lat - lat) * METERS_PER_DEGREE
}

/** What the screen can ask about the last recording. */
class RecordingActions internal constructor(
    /** What would be shared, with its ends cut off. Empty with none, or with one too short. */
    internal val read: suspend () -> List<RecordedFix>,
    val delete: () -> Unit,
)

/** Records the positions of the last trip on the phone, for a bug report. Only while the driver has it on. */
internal class DriveRecorder(
    private val file: File,
    private val scope: CoroutineScope,
    /** One at a time, so the positions are written in order. */
    private val lane: CoroutineDispatcher,
    private val wanted: () -> Boolean,
) {
    /** The trip the file is of, and how many positions it has. Touched on [lane] only. */
    private var trip: Int? = null
    private var written = 0

    val actions = RecordingActions(::read) { scope.launch(lane) { quietly { clear() } } }

    fun saw(
        fix: LocationFix,
        during: Int,
    ) {
        if (!wanted()) return
        scope.launch(lane) {
            quietly {
                if (trip != during) {
                    clear()
                    trip = during
                }
                if (written < MAX_FIXES) {
                    file.appendText(fix.recorded().line() + "\n")
                    written += 1
                }
            }
        }
    }

    /** The next position starts a new file. */
    private fun clear() {
        trip = null
        written = 0
        if (file.exists() && !file.delete()) throw IOException("the recording was not deleted")
    }

    private suspend fun read(): List<RecordedFix> =
        withContext(lane) {
            quietly { if (file.isFile) file.readLines().mapNotNull(::recordedFrom).trimmed() else null }.orEmpty()
        }

    private fun <T> quietly(work: () -> T): T? =
        try {
            work()
        } catch (e: IOException) {
            Log.w(TAG, "The recording failed (${e.javaClass.simpleName})")
            null
        }
}

internal fun driveRecorder(
    folder: File,
    scope: CoroutineScope,
    io: CoroutineDispatcher,
    state: StateFlow<UiState>,
) = DriveRecorder(File(folder, "last-drive.csv"), scope, io.limitedParallelism(1)) { state.value.preferences.developer.recordsDrives }
