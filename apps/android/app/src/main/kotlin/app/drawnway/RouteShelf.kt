package app.drawnway

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

private const val TAG = "RouteShelf"

/** Runs the library's file work off the main thread and publishes the list after each change. */
internal class RouteShelf(
    private val library: RouteLibrary,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val state: MutableStateFlow<UiState>,
) {
    fun load() = change { list() }

    fun rename(
        id: String,
        name: String,
    ) = change { rename(id, name) }

    fun delete(id: String) = change { delete(id) }

    /** Call it off the main thread. */
    fun bytes(id: String): ByteArray? = library.bytes(id)

    /**
     * Call it off the main thread. A route that cannot be kept can still be driven now, so this
     * failure only goes to the log.
     */
    fun keep(
        bytes: ByteArray,
        route: LoadedRoute,
    ) {
        try {
            val saved = library.add(bytes, route, System.currentTimeMillis())
            state.update { it.copy(saved = saved) }
        } catch (e: IOException) {
            Log.w(TAG, "The route was not kept in the library (${e.javaClass.simpleName})")
        }
    }

    private fun change(work: RouteLibrary.() -> List<SavedRoute>) {
        scope.launch(io) {
            try {
                val saved = library.work()
                state.update { it.copy(saved = saved) }
            } catch (e: IOException) {
                Log.w(TAG, "The route library could not be changed (${e.javaClass.simpleName})")
                state.update { it.copy(problem = Problem.Other) }
            }
        }
    }
}
