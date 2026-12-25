package app.drawnway

import android.util.Log
import app.drawnway.core.TripTotals
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

private const val TAG = "TripLog"
private const val MAX_TRIPS = 200
private const val MAX_NAME = 80
private const val FIELDS = 5
private const val ARRIVED_FIELD = 3
private const val NAME_FIELD = 4
private const val OVER_FIELD = 5
private const val COST_FIELD = 6
private const val FIELDS_WITH_COST = 7
private const val NEW_SUFFIX = ".new"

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
    /** Seconds over the speed the driver chose to be warned at. Null when none was chosen. */
    val overLimitS: Double? = null,
    /** What a kilometer cost when the trip ended, in millionths of the driver's currency. */
    val costPerKmMicros: Long? = null,
)

/**
 * The trips driven, newest first, in one small file in the app's private storage. They leave the
 * device only in a backup or a table the driver saves.
 */
internal class TripLog(
    private val file: File,
) {
    private val lock = Any()

    /** The trips kept. A file that cannot be read shows as no trips, and is left as it is. */
    fun list(): List<TripEntry> =
        synchronized(lock) {
            try {
                read()
            } catch (e: IOException) {
                Log.w(TAG, "The trip history could not be read (${e.javaClass.simpleName})")
                emptyList()
            }
        }

    @Throws(IOException::class)
    fun add(entry: TripEntry): List<TripEntry> = synchronized(lock) { (listOf(entry) + read()).take(MAX_TRIPS).also(::write) }

    /** Adds the trips of a backup, those already here once. */
    @Throws(IOException::class)
    fun merge(trips: List<TripEntry>): List<TripEntry> =
        synchronized(lock) {
            (read() + trips)
                .distinctBy { it.endedAtMillis }
                .sortedByDescending { it.endedAtMillis }
                .take(MAX_TRIPS)
                .also(::write)
        }

    /** Forgets the trip that ended at [endedAtMillis], also in the copy a failed write left behind. */
    @Throws(IOException::class)
    fun remove(endedAtMillis: Long): List<TripEntry> =
        synchronized(lock) { read().filterNot { it.endedAtMillis == endedAtMillis }.also(::write) }

    @Throws(IOException::class)
    fun clear(): List<TripEntry> =
        synchronized(lock) {
            // The copy a failed write left behind holds the same trips, so it goes too.
            val left = File(file.parentFile, file.name + NEW_SUFFIX)
            if (left.exists() && !left.delete()) throw IOException("could not delete the trip history")
            if (file.exists() && !file.delete()) throw IOException("could not delete the trip history")
            emptyList()
        }

    /** Throws when the file is there and cannot be read: a trip added then would erase the rest. */
    @Throws(IOException::class)
    private fun read(): List<TripEntry> =
        if (file.exists()) file.useLines { lines -> lines.take(MAX_TRIPS).mapNotNull(::entryOf).toList() } else emptyList()

    private fun write(entries: List<TripEntry>) {
        // Written beside the file and moved over it, so a crash half way leaves the old one.
        val next = File(file.parentFile, file.name + NEW_SUFFIX)
        try {
            next.writeText(encodeTrips(entries))
            if (!next.renameTo(file)) throw IOException("could not replace the trip history")
        } finally {
            // Gone after the move. After a failure it would keep trips the driver may clear.
            if (next.exists() && !next.delete()) Log.w(TAG, "A copy of the trip history was left behind")
        }
    }
}

/** The trips as the text they are kept in, one per line, and back. A damaged line is left out. */
internal fun encodeTrips(trips: List<TripEntry>): String = trips.joinToString("") { it.line() + "\n" }

internal fun decodeTrips(text: String): List<TripEntry> =
    text
        .lineSequence()
        .take(MAX_TRIPS)
        .mapNotNull(::entryOf)
        .toList()

private fun TripEntry.line(): String {
    val shown = name.orEmpty().filterNot { it == '\t' || it == '\n' || it == '\r' }.take(MAX_NAME)
    // The two figures that came later stand after the name, and only when there are any.
    val later = if (overLimitS == null && costPerKmMicros == null) emptyList() else listOf(overLimitS ?: "", costPerKmMicros ?: "")
    return (listOf(endedAtMillis, distanceM, durationS, arrived, shown) + later).joinToString("\t")
}

/** A line of the file as a trip, or null for one that is damaged. */
private fun entryOf(line: String): TripEntry? {
    val fields = line.split('\t')
    if (fields.size != FIELDS && fields.size != FIELDS_WITH_COST) return null
    val ended = fields[0].toLongOrNull()
    val distance = fields[1].toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }
    val duration = fields[2].toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }
    if (ended == null || distance == null || duration == null) return null
    return TripEntry(
        endedAtMillis = ended,
        distanceM = distance,
        durationS = duration,
        arrived = fields[ARRIVED_FIELD] == "true",
        name = fields[NAME_FIELD].take(MAX_NAME).ifBlank { null },
        overLimitS = fields.getOrNull(OVER_FIELD)?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 },
        costPerKmMicros = fields.getOrNull(COST_FIELD)?.toLongOrNull()?.takeIf { it in COST_PER_KM_MICROS },
    )
}

private const val METERS_PER_KM = 1000.0
private const val SECONDS_PER_MINUTE = 60.0

/** Characters a spreadsheet reads as the start of a formula. A name never is one. */
private const val FORMULA_STARTS = "=+-@\t\r"

/**
 * The trips as a table a spreadsheet opens: one line each, newest first, in units and number
 * forms that do not depend on the language. The driver hands it to the app they pick.
 */
internal fun tripsCsv(
    trips: List<TripEntry>,
    zone: ZoneId,
): String =
    buildString {
        // Columns for what came later are written only when a trip has them.
        val later = trips.any { it.overLimitS != null || it.costPerKmMicros != null }
        append("ended,distance_km,duration_min,arrived,route")
        append(if (later) ",over_limit_min,cost\n" else "\n")
        for (trip in trips) {
            val ended = DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(Instant.ofEpochMilli(trip.endedAtMillis).atZone(zone).withNano(0))
            val km = String.format(Locale.ROOT, "%.2f", trip.distanceM / METERS_PER_KM)
            val minutes = String.format(Locale.ROOT, "%.1f", trip.durationS / SECONDS_PER_MINUTE)
            append(ended)
                .append(',')
                .append(km)
                .append(',')
                .append(minutes)
                .append(',')
            append(if (trip.arrived) "yes" else "no").append(',').append(csvText(trip.name.orEmpty()))
            if (later) append(',').append(overMinutes(trip)).append(',').append(tripCost(trip)?.toPlainString().orEmpty())
            append('\n')
        }
    }

/** Where the exported history is written, under the folder other apps are handed files from. */
internal const val SHARED_TRIPS_NAME = "drawnway-trips.csv"

/**
 * The file one export of the history is written to, in a folder of its own beside the shared
 * copies of routes. The app it is handed to keeps its leave to read that file: with a file
 * per export it reads what the driver sent it and never a later history sent to someone else.
 * The folders are cleared with the other shared copies, by their age.
 */
internal fun sharedTripsFile(
    cache: File,
    id: String = UUID.randomUUID().toString(),
): File = File(cache, "$SHARED_TRIPS_PARENT/$SHARED_TRIPS_PREFIX$id/$SHARED_TRIPS_NAME")

private const val SHARED_TRIPS_PARENT = "shared"
private const val SHARED_TRIPS_PREFIX = "trips-"

/** Removes every copy of the history written under [cache] to hand to another app. */
internal fun forgetSharedTrips(cache: File) {
    File(cache, SHARED_TRIPS_PARENT)
        .listFiles { folder -> folder.name.startsWith(SHARED_TRIPS_PREFIX) }
        ?.forEach { it.deleteRecursively() }
}

/**
 * Writes a text to a file in a folder made for it. It fails when the folder is there already:
 * a copy handed to another app is never written over.
 */
@Throws(IOException::class)
internal fun writeNew(
    file: File,
    text: String,
) {
    if (file.parentFile?.mkdirs() != true) throw IOException("could not make the folder of the shared copy")
    try {
        file.writeText(text)
    } catch (e: IOException) {
        // Half a file is worse than none: whoever is handed it would take it for the history.
        file.delete()
        throw e
    }
}

/** Writes a text to a new file to hand to another app. Null when it cannot be written. */
internal fun writeShared(
    file: File,
    text: String,
): File? =
    try {
        writeNew(file, text)
        file
    } catch (e: IOException) {
        Log.w(TAG, "The file to share could not be written (${e.javaClass.simpleName})")
        null
    }

/** A text as one field of the table: quoted, and never read as a formula by a spreadsheet. */
private fun csvText(text: String): String {
    val plain = if (text.isNotEmpty() && text[0] in FORMULA_STARTS) "'$text" else text
    return '"' + plain.replace("\"", "\"\"") + '"'
}

/** Keeps the history current on screen. The file is touched on the file dispatcher only. */
internal class TripHistory(
    private val log: TripLog,
    private val scope: CoroutineScope,
    files: CoroutineDispatcher,
    private val state: MutableStateFlow<UiState>,
    private val wallClock: () -> Long,
) {
    /** One change at a time, so what the screen shows is what the last one left. */
    private val inOrder = files.limitedParallelism(1)

    fun load() = change { list() }

    /** Adds the trips of a backup. Answers, once they are written, whether they were. */
    suspend fun restore(trips: List<TripEntry>): Boolean = withContext(inOrder) { changed { merge(trips) } }

    /** Adds a trip that just ended. One that barely moved is not kept. */
    fun record(
        totals: TripTotals,
        name: String?,
    ) {
        if (totals.distanceM < MIN_TRIP_M) return
        val entry = tripEntryOf(totals, name, state.value.preferences, wallClock())
        change { add(entry) }
    }

    /**
     * Forgets every trip, and with them the copies written under [cache] to hand to other
     * apps: one of those still served after the list is empty would be the history all the same.
     */
    fun clear(cache: File) =
        change {
            forgetSharedTrips(cache)
            clear()
        }

    /** Forgets one trip. The copies handed out hold it too, so they go as well. */
    fun remove(
        endedAtMillis: Long,
        cache: File,
    ) = change {
        forgetSharedTrips(cache)
        remove(endedAtMillis)
    }

    /**
     * The history as a new file under [cache] to hand to another app, written where the history
     * itself is read and written. Null when it cannot be written.
     */
    suspend fun sharedCopy(
        cache: File,
        zone: ZoneId,
    ): File? = withContext(inOrder) { writeShared(sharedTripsFile(cache), tripsCsv(state.value.trips, zone)) }

    /** Writes the history as a table to the file the driver picked. Answers whether it was written. */
    suspend fun saveCsv(
        open: () -> OutputStream?,
        zone: ZoneId,
    ): Boolean = withContext(inOrder) { writeCsv(open, tripsCsv(state.value.trips, zone)) }

    private fun change(work: TripLog.() -> List<TripEntry>) {
        scope.launch(inOrder) { changed(work) }
    }

    private fun changed(work: TripLog.() -> List<TripEntry>): Boolean =
        try {
            val trips = log.work()
            state.update { it.copy(trips = trips) }
            true
        } catch (e: IOException) {
            // The trip itself is not affected: only its line in the history is missing.
            Log.w(TAG, "The trip history could not be changed (${e.javaClass.simpleName})")
            false
        }
}
