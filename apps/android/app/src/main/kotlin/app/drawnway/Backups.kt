package app.drawnway

import android.content.ContentResolver
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

private const val TAG = "Backups"

/**
 * Saves the choices and the routes to a file the user picks, and brings them back from one.
 * The work outlives the screen that asked for it, and its result is one line on the panel.
 */
internal class Backups(
    private val resolver: ContentResolver,
    private val scope: CoroutineScope,
    private val dispatchers: DriveDispatchers,
    private val state: MutableStateFlow<UiState>,
    private val shelf: RouteShelf,
    private val loader: RouteLoader,
    /** Applies a restored profile. Called on the main thread. */
    private val apply: (Preferences) -> Unit,
) {
    fun save(uri: Uri) = run { write(uri) }

    fun restore(uri: Uri) = run { read(uri) }

    // The file belongs to another app's provider, which can fail with any exception, and a
    // damaged zip is reported by the reader as an IllegalArgumentException.
    @Suppress("TooGenericExceptionCaught")
    private fun run(work: suspend () -> Note) {
        scope.launch(dispatchers.io) {
            val done =
                try {
                    work()
                } catch (e: CancellationException) {
                    // The session is closing. That is not a backup that failed.
                    throw e
                } catch (e: IOException) {
                    failed(e)
                } catch (e: RuntimeException) {
                    failed(e)
                }
            state.update { if (done != null) it.copy(note = done, problem = null) else it.copy(note = null, problem = Problem.Backup) }
        }
    }

    /** Only the class is logged: the message can hold a file name. */
    private fun failed(cause: Exception): Note? {
        Log.w(TAG, "The backup failed (${cause.javaClass.simpleName})")
        return null
    }

    private suspend fun write(uri: Uri): Note {
        val current = state.value
        // Oldest first: restoring them in this order leaves the newest on top again.
        val routes = current.saved.sortedBy { it.addedAtMillis }.takeLast(BACKUP_MAX_ROUTES)
        val stream = resolver.openOutputStream(uri, "wt") ?: throw IOException("no stream")
        var used = 0L
        var written = 0
        BackupWriter(stream).use { backup ->
            backup.settings(current.preferences.toValues())
            backup.names(routes.withIndex().mapNotNull { (number, route) -> route.name?.let { number to it } }.toMap())
            for ((number, route) in routes.withIndex()) {
                currentCoroutineContext().ensureActive()
                // A file that is gone or would not fit is left out, and the note says so.
                val bytes = shelf.bytes(route.id)?.takeIf { used + it.size <= BACKUP_ROUTE_BYTES } ?: continue
                backup.route(number, bytes)
                used += bytes.size
                written += 1
            }
        }
        return if (written < current.saved.size) Note.BackupSavedPartly else Note.BackupSaved
    }

    private suspend fun read(uri: Uri): Note {
        val stream = resolver.openInputStream(uri) ?: throw IOException("no stream")
        val count = Restored()
        try {
            BackupReader(stream).use { backup -> restoreEach(backup, count) }
        } catch (e: IOException) {
            // What was restored before the file went bad is kept, so the note must not say
            // nothing happened.
            failed(e)
            count.refused += 1
        }
        return when {
            count.kept == 0 -> throw IOException("nothing was restored")
            count.refused == 0 -> Note.BackupRestored
            else -> Note.BackupRestoredPartly
        }
    }

    private suspend fun restoreEach(
        backup: BackupReader,
        count: Restored,
    ) {
        while (true) {
            currentCoroutineContext().ensureActive()
            val restored =
                when (val item = backup.next() ?: break) {
                    is BackupItem.Settings -> withContext(dispatchers.main) { apply(preferencesOf(item.values)) }.let { true }
                    is BackupItem.Route -> loader.restore(item.bytes, item.name)
                }
            if (restored) count.kept += 1 else count.refused += 1
        }
    }

    /** How a restore went so far, counted where a failure half way can still read it. */
    private class Restored {
        var kept = 0
        var refused = 0
    }
}
