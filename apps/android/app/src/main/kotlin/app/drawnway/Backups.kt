package app.drawnway

import android.content.ContentResolver
import android.net.Uri
import android.util.Log
import app.drawnway.voice.VoicePackStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

private const val TAG = "Backups"

/** How a backup asked for is going. */
sealed interface BackupProgress {
    data object None : BackupProgress

    data object Busy : BackupProgress

    data class Done(
        val note: Note,
    ) : BackupProgress

    data object Failed : BackupProgress
}

/**
 * Saves the choices and the routes to a file the user picks, and brings them back from one.
 * The work outlives the screen that asked for it, and its result is one line on the panel.
 */
internal class Backups(
    private val resolver: ContentResolver,
    /** Where the copy of a backup being restored is kept meanwhile. */
    private val scratch: File,
    private val scope: CoroutineScope,
    private val dispatchers: DriveDispatchers,
    private val state: MutableStateFlow<UiState>,
    private val shelf: RouteShelf,
    private val loader: RouteLoader,
    /** Applies a restored profile. Called on the main thread. */
    private val apply: (Map<String, String>) -> Unit,
    /** Adds restored places to the saved ones, and answers how many of them fit. Called on the main thread. */
    private val addPlaces: (BackupItem.Places) -> Kept,
    /** The places refused, the trips and the recorded voices. */
    private val rest: BackupRest,
    /** Opens an encrypted backup before it is restored. */
    val unlock: BackupUnlock = BackupUnlock { null },
) {
    private val _progress = MutableStateFlow<BackupProgress>(BackupProgress.None)

    /** How the last save or restore of a file went, for where it was asked for. */
    val progress: StateFlow<BackupProgress> = _progress.asStateFlow()

    fun save(uri: Uri) = run { write { resolver.openOutputStream(uri, "wt") } }

    fun restore(uri: Uri) = run { read(uri) }

    /** Writes a backup to a file of the app, for it to be sent somewhere. */
    suspend fun saveTo(file: File): Note = withContext(dispatchers.io) { write { file.outputStream() } }

    /** Restores a backup that was brought to a file of the app. Once begun it is not stopped half way. */
    suspend fun restoreFrom(file: File): Note =
        withContext(dispatchers.io) { unlock.opened(file) { plain -> withContext(NonCancellable) { take(plain) } } }

    // The file belongs to another app's provider, which can fail with any exception, and a
    // damaged zip is reported by the reader as an IllegalArgumentException.
    @Suppress("TooGenericExceptionCaught")
    private fun run(work: suspend () -> Note) {
        if (_progress.value == BackupProgress.Busy) return
        _progress.value = BackupProgress.Busy
        scope.launch(dispatchers.io) {
            val done =
                try {
                    work()
                } catch (e: CancellationException) {
                    // The session is closing. That is not a backup that failed.
                    throw e
                } catch (_: RestorePutAway) {
                    _progress.value = BackupProgress.None
                    return@launch
                } catch (e: IOException) {
                    failed(e)
                } catch (e: RuntimeException) {
                    failed(e)
                }
            _progress.value = done?.let(BackupProgress::Done) ?: BackupProgress.Failed
            state.update { if (done != null) it.copy(note = done, problem = null) else it.copy(note = null, problem = Problem.Backup) }
        }
    }

    /** Only the class is logged: the message can hold a file name. */
    private fun failed(cause: Exception): Note? {
        Log.w(TAG, "The backup failed (${cause.javaClass.simpleName})")
        return null
    }

    private suspend fun write(open: () -> OutputStream?): Note {
        val current = state.value
        // Oldest first: restoring them in this order leaves the newest on top again.
        val routes = current.ownRoutes.sortedBy { it.addedAtMillis }.takeLast(BACKUP_MAX_ROUTES)
        val stream = open() ?: throw IOException("no stream")
        val numbers = HashMap<String, Int>()
        var used = 0L
        var written = 0
        var leftOut = 0
        BackupWriter(stream).use { backup ->
            backup.settings(current.preferences.toValues())
            writeLists(backup, current)
            backup.names(routes.withIndex().mapNotNull { (number, route) -> route.name?.let { number to it } }.toMap())
            backup.folders(routes.withIndex().mapNotNull { (number, route) -> route.folder?.let { number to it } }.toMap())
            for ((number, route) in routes.withIndex()) {
                currentCoroutineContext().ensureActive()
                // A file that is gone or would not fit is left out, and the note says so.
                val bytes = shelf.bytes(route.id)?.takeIf { used + it.size <= BACKUP_ROUTE_BYTES } ?: continue
                backup.route(number, bytes)
                used += bytes.size
                numbers[route.id] = number
                written += 1
            }
            writeOfRoutes(backup, numbers)
            // Last, in the room the routes left.
            val packs = rest.voices.list()
            leftOut = current.ownRoutes.size - written + packs.size
            for (pack in packs.take(BACKUP_MAX_VOICES)) {
                currentCoroutineContext().ensureActive()
                val size = pack.files.sumOf(File::length)
                if (used + size > BACKUP_ROUTE_BYTES) continue
                backup.voice(pack.id) { rest.voices.export(pack, it) }
                used += size
                leftOut -= 1
            }
        }
        return if (leftOut > 0) Note.BackupSavedPartly else Note.BackupSaved
    }

    private suspend fun writeLists(
        backup: BackupWriter,
        current: UiState,
    ) {
        if (current.places.isNotEmpty()) backup.places(current.places, current.marks)
        withContext(dispatchers.main) { rest.refused.backup() }?.let(backup::refused)
        if (current.trips.isNotEmpty()) backup.trips(current.trips)
        if (current.ownAlerts.isNotEmpty()) backup.ownAlerts(current.ownAlerts)
    }

    /** What is said of the routes written, by the [numbers] they were written under. */
    private suspend fun writeOfRoutes(
        backup: BackupWriter,
        numbers: Map<String, Int>,
    ) {
        val plans =
            rest.planned.plans.value
                .mapNotNull { it.withRoute { id -> numbers[id]?.toString() } }
        if (plans.isNotEmpty()) backup.plans(plans)
        val answers =
            numbers.flatMap { (id, number) ->
                listOf(false, true).mapNotNull { back ->
                    shelf.answers(id, back)?.let(KeptAsDrawn::decode)?.let { RouteAnswers(number, back, it) }
                }
            }
        if (answers.isNotEmpty()) backup.answers(answers)
    }

    private suspend fun read(uri: Uri): Note {
        // Copied first, so the file is read twice as the same file, and never held in memory.
        val copy = File.createTempFile("restore", ".zip", scratch)
        try {
            (resolver.openInputStream(uri) ?: throw IOException("no stream")).use { it.copyCapped(copy) }
            return unlock.opened(copy) { take(it) }
        } finally {
            if (!copy.delete()) Log.w(TAG, "The copy of a backup was left in the cache")
        }
    }

    private suspend fun take(copy: File): Note {
        // Read to its end before anything changes: a file that turns out damaged, too large or
        // from a newer version restores nothing, instead of half of what it holds.
        val found = each(copy) {}
        val kept = ArrayList<Kept>(found)
        val ids = HashMap<Int, String>()
        each(copy) { kept += restore(it, ids) }
        rest.voicesChanged()
        return restoreNote(kept) ?: throw IOException("nothing was restored")
    }

    /** Hands over each item of the backup in turn, one in memory at a time, and counts them. */
    private suspend inline fun each(
        backup: File,
        use: (BackupItem) -> Unit,
    ): Int =
        BackupReader(backup.inputStream().buffered()).use { reader ->
            var count = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                use(reader.next() ?: break)
                count += 1
            }
            count
        }

    private suspend fun restore(
        item: BackupItem,
        /** The id each route of the backup has here, by its number there. */
        ids: MutableMap<Int, String>,
    ): Kept {
        currentCoroutineContext().ensureActive()
        return when (item) {
            is BackupItem.Settings -> withContext(dispatchers.main) { apply(item.values) }.let { Kept.All }
            is BackupItem.Places -> withContext(dispatchers.main) { addPlaces(item) }
            is BackupItem.Refused -> withContext(dispatchers.main) { rest.refused.restore(item.text) }
            is BackupItem.Trips -> if (rest.trips.restore(item.trips)) Kept.All else Kept.None
            is BackupItem.Voice -> if (rest.voices.restore(item.id, item.archive)) Kept.All else Kept.None
            is BackupItem.OwnAlerts -> state.update { it.copy(ownAlerts = added(it.ownAlerts, item.alerts)) }.let { Kept.All }
            is BackupItem.Plans -> withContext(dispatchers.main) { restorePlans(item.plans, ids) }
            is BackupItem.Answers -> restoreAnswers(item.answers, ids)
            is BackupItem.Route -> restoreRoute(item, ids)
        }
    }

    private suspend fun restoreRoute(
        item: BackupItem.Route,
        ids: MutableMap<Int, String>,
    ): Kept {
        ids[item.number] = loader.restored(item.bytes, item.name, item.folder) ?: return Kept.None
        return Kept.All
    }

    private fun restorePlans(
        plans: List<PlannedDrive>,
        ids: Map<Int, String>,
    ): Kept {
        // One whose time is past is left out, and is not a part that failed.
        val due = currentPlans(plans, System.currentTimeMillis()).mapNotNull { plan -> plan.withRoute { ids[it.toIntOrNull()] } }
        val added = due.count(rest.planned::add)
        return if (added == due.size) Kept.All else Kept.Some
    }

    private suspend fun restoreAnswers(
        answers: List<RouteAnswers>,
        ids: Map<Int, String>,
    ): Kept {
        var all = true
        for (one in answers) {
            val id = ids[one.number] ?: continue
            // A route already here has answers as new or newer, with the rules of the map beside them.
            if (shelf.answers(id, one.reversed) == null) all = shelf.keepAnswers(id, one.reversed, one.kept.encode()) && all
        }
        return if (all) Kept.All else Kept.Some
    }
}

/** The plan with what [idOf] gives for its route. Null for a plan of a route that is not there. */
internal fun PlannedDrive.withRoute(idOf: (String) -> String?): PlannedDrive? =
    routeId?.let { old -> idOf(old)?.let { copy(routeId = it) } } ?: takeIf { routeId == null }

/**
 * The choices of a backup over those of this device. What the driver agreed to be sent out was
 * agreed on one device, so no backup agrees to it on another.
 */
internal fun restoredOver(
    kept: Preferences,
    values: Map<String, String>,
): Preferences =
    preferencesOf(values, kept).copy(
        country = kept.country,
        onlineLookups = kept.onlineLookups,
        weatherAhead = kept.weatherAhead,
        phoneVoice = kept.phoneVoice,
        calendarDrives = kept.calendarDrives,
        learnTrips = kept.learnTrips,
        developer = kept.developer,
    )

/** What a backup holds beside the choices, the places and the routes. */
internal class BackupRest(
    val refused: KeptAvoided,
    val trips: TripHistory,
    val voices: VoicePackStore,
    val planned: PlannedDrives,
    /** Lists the voices again, once some came back. */
    val voicesChanged: () -> Unit,
)

/** Copies a stream to [target]. A backup is never larger packed than the size it may unpack to. */
@Throws(IOException::class)
private suspend fun InputStream.copyCapped(target: File) {
    target.outputStream().use { output ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var copied = 0L
        while (true) {
            // A restore given up, with the service gone, stops here and not at the end of the file.
            currentCoroutineContext().ensureActive()
            val read = read(buffer)
            if (read < 0) break
            copied += read
            if (copied > BACKUP_MAX_BYTES) throw IOException("the backup is too large")
            output.write(buffer, 0, read)
        }
    }
}

/**
 * What to say after a restore, from how much of each item of the backup was put back. Null
 * when nothing was: a part of one item is something, and is said as a part.
 */
internal fun restoreNote(kept: List<Kept>): Note? =
    when {
        kept.all { it == Kept.None } -> null
        kept.all { it == Kept.All } -> Note.BackupRestored
        else -> Note.BackupRestoredPartly
    }
