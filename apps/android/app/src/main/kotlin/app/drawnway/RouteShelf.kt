package app.drawnway

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

private const val TAG = "RouteShelf"

/**
 * Runs the library's file work off the main thread and publishes the list after each change.
 * The work runs one job at a time, in the order it was asked for: two changes never read the
 * same index and lose one of them, and the list is published in the order it was written.
 */
internal class RouteShelf(
    private val library: RouteLibrary,
    private val scope: CoroutineScope,
    io: CoroutineDispatcher,
    private val state: MutableStateFlow<UiState>,
) {
    private val files = io.limitedParallelism(1)

    fun load() = change { list() }

    fun rename(
        id: String,
        name: String,
    ) = change { rename(id, name) }

    fun delete(id: String) = change { delete(id) }

    /** The file of a saved route with the entry that names it, or null when it is gone. */
    suspend fun open(id: String): Pair<SavedRoute, ByteArray>? =
        withContext(files) {
            val entry = library.list().firstOrNull { it.id == id }
            val bytes = library.bytes(id)
            if (entry == null || bytes == null) null else entry to bytes
        }

    /**
     * Keeps a route and returns its entry, or null when it could not be kept. Such a route can
     * still be driven now, and the caller tells the user it was not saved.
     */
    suspend fun keep(
        bytes: ByteArray,
        route: LoadedRoute,
    ): SavedRoute? =
        withContext(files) {
            try {
                val saved = library.add(bytes, route, System.currentTimeMillis())
                state.update { it.copy(saved = saved) }
                saved.firstOrNull()
            } catch (e: IOException) {
                Log.w(TAG, "The route was not kept in the library (${e.javaClass.simpleName})")
                null
            }
        }

    private fun change(work: RouteLibrary.() -> List<SavedRoute>) {
        scope.launch(files) {
            try {
                val saved = library.work()
                // A change that works takes away the message of the one that failed, and only it.
                state.update { it.copy(saved = saved, problem = it.problem.takeUnless { shown -> shown == Problem.Library }) }
            } catch (e: IOException) {
                Log.w(TAG, "The route library could not be changed (${e.javaClass.simpleName})")
                state.update { it.copy(problem = Problem.Library) }
            }
        }
    }
}
