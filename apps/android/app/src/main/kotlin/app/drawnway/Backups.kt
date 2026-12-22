package app.drawnway

import android.content.ContentResolver
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CoroutineScope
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
    fun save(uri: Uri) = run(Note.BackupSaved) { write(uri) }

    fun restore(uri: Uri) = run(Note.BackupRestored) { read(uri) }

    // The file belongs to another app's provider, which can fail with any exception, and a
    // damaged zip is reported by the reader as an IllegalArgumentException.
    @Suppress("TooGenericExceptionCaught")
    private fun run(
        done: Note,
        work: suspend () -> Unit,
    ) {
        scope.launch(dispatchers.io) {
            val worked =
                try {
                    work()
                    true
                } catch (e: IOException) {
                    failed(e)
                } catch (e: RuntimeException) {
                    failed(e)
                }
            state.update { if (worked) it.copy(note = done, problem = null) else it.copy(note = null, problem = Problem.Backup) }
        }
    }

    /** Only the class is logged: the message can hold a file name. */
    private fun failed(cause: Exception): Boolean {
        Log.w(TAG, "The backup failed (${cause.javaClass.simpleName})")
        return false
    }

    private suspend fun write(uri: Uri) {
        val current = state.value
        // Oldest first: restoring them in this order leaves the newest on top again.
        val routes = current.saved.sortedBy { it.addedAtMillis }.takeLast(BACKUP_MAX_ROUTES)
        val stream = resolver.openOutputStream(uri, "wt") ?: throw IOException("no stream")
        BackupWriter(stream).use { backup ->
            backup.settings(current.preferences.toValues())
            backup.names(routes.withIndex().mapNotNull { (number, route) -> route.name?.let { number to it } }.toMap())
            for ((number, route) in routes.withIndex()) {
                shelf.open(route.id)?.let { (_, bytes) -> backup.route(number, bytes) }
            }
        }
    }

    private suspend fun read(uri: Uri) {
        val stream = resolver.openInputStream(uri) ?: throw IOException("no stream")
        var found = 0
        BackupReader(stream).use { backup ->
            while (true) {
                when (val item = backup.next() ?: break) {
                    is BackupItem.Settings -> withContext(dispatchers.main) { apply(preferencesOf(item.values)) }
                    is BackupItem.Route -> loader.restore(item.bytes, item.name)
                }
                found += 1
            }
        }
        if (found == 0) throw IOException("nothing to restore")
    }
}
