package app.drawnway

import android.util.Log
import app.drawnway.core.TripTotals
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException

private const val TAG = "TripLog"
private const val MAX_TRIPS = 200
private const val MAX_NAME = 80
private const val FIELDS = 5
private const val ARRIVED_FIELD = 3
private const val NAME_FIELD = 4

/** Shorter than this is a start by mistake, not a trip worth keeping. */
private const val MIN_TRIP_M = 200.0

/** One trip that ended, as the history shows it. */
data class TripEntry(
    val endedAtMillis: Long,
    val distanceM: Double,
    val durationS: Double,
    val arrived: Boolean,
    /** The name of the route driven, if it had one. */
    val name: String?,
)

/**
 * The trips driven, newest first, in one small file in the app's private storage. They never
 * leave the device and are not part of a backup.
 */
internal class TripLog(
    private val file: File,
) {
    private val lock = Any()

    fun list(): List<TripEntry> = synchronized(lock) { read() }

    @Throws(IOException::class)
    fun add(entry: TripEntry): List<TripEntry> = synchronized(lock) { (listOf(entry) + read()).take(MAX_TRIPS).also(::write) }

    @Throws(IOException::class)
    fun clear(): List<TripEntry> =
        synchronized(lock) {
            if (file.exists() && !file.delete()) throw IOException("could not delete the trip history")
            emptyList()
        }

    private fun read(): List<TripEntry> =
        try {
            if (file.exists()) file.useLines { lines -> lines.take(MAX_TRIPS).mapNotNull(::entryOf).toList() } else emptyList()
        } catch (e: IOException) {
            Log.w(TAG, "The trip history could not be read (${e.javaClass.simpleName})")
            emptyList()
        }

    private fun write(entries: List<TripEntry>) {
        // Written beside the file and moved over it, so a crash half way leaves the old one.
        val next = File(file.parentFile, file.name + ".new")
        next.writeText(entries.joinToString("") { it.line() + "\n" })
        if (!next.renameTo(file)) throw IOException("could not replace the trip history")
    }
}

private fun TripEntry.line(): String {
    val shown = name.orEmpty().filterNot { it == '\t' || it == '\n' || it == '\r' }.take(MAX_NAME)
    return listOf(endedAtMillis, distanceM, durationS, arrived, shown).joinToString("\t")
}

/** A line of the file as a trip, or null for one that is damaged. */
private fun entryOf(line: String): TripEntry? {
    val fields = line.split('\t', limit = FIELDS)
    if (fields.size != FIELDS) return null
    val ended = fields[0].toLongOrNull()
    val distance = fields[1].toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }
    val duration = fields[2].toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }
    if (ended == null || distance == null || duration == null) return null
    return TripEntry(ended, distance, duration, fields[ARRIVED_FIELD] == "true", fields[NAME_FIELD].take(MAX_NAME).ifBlank { null })
}

/** Keeps the history current on screen. The file is touched on the file dispatcher only. */
internal class TripHistory(
    private val log: TripLog,
    private val scope: CoroutineScope,
    private val files: CoroutineDispatcher,
    private val state: MutableStateFlow<UiState>,
    private val wallClock: () -> Long,
) {
    fun load() = change { list() }

    /** Adds a trip that just ended. One that barely moved is not kept. */
    fun record(
        totals: TripTotals,
        name: String?,
    ) {
        if (totals.distanceM < MIN_TRIP_M) return
        val entry = TripEntry(wallClock(), totals.distanceM, totals.durationS, totals.arrived, name)
        change { add(entry) }
    }

    fun clear() = change { clear() }

    private fun change(work: TripLog.() -> List<TripEntry>) {
        scope.launch(files) {
            try {
                val trips = log.work()
                state.update { it.copy(trips = trips) }
            } catch (e: IOException) {
                // The trip itself is not affected: only its line in the history is missing.
                Log.w(TAG, "The trip history could not be changed (${e.javaClass.simpleName})")
            }
        }
    }
}
