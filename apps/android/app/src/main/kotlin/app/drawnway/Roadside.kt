package app.drawnway

import android.util.Log
import app.drawnway.core.RoadMarks
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

private const val TAG = "Roadside"

/** What stands beside a road changes slowly: an answer is good for this long. */
private const val FRESH_FOR_MS = 30L * 24 * 60 * 60 * 1000

/** The core, as far as this needs it. Both run on the thread of the core. */
internal class RoadsideCore(
    /** What to ask the map service about the loaded route. Null with no route. */
    val query: suspend () -> String?,
    /** Hands the answer to the core. Null when it is not one. */
    val take: suspend (ByteArray) -> RoadMarks?,
)

/**
 * The speed cameras and traffic lights beside the open route, from the map service. They are
 * asked for once for a route and kept on the device with it, so they are there with no
 * network the next time, and the service is asked again only when the answer is old.
 */
internal class Roadside(
    private val state: MutableStateFlow<UiState>,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    /** Asks the map service. Null when it gave no answer. */
    private val ask: suspend (String) -> ByteArray?,
    private val core: RoadsideCore,
    private val folder: File,
    private val wallClock: () -> Long,
) {
    private var loading: Job? = null

    /** Called when a route opens, and when the driver turns the marks on or off. */
    fun refresh() {
        loading?.cancel()
        val route = state.value.route
        state.update { it.copy(roadMarks = null) }
        if (route == null || route.toPlace != null || !state.value.preferences.roadMarks) return
        loading =
            scope.launch {
                val marks = marksOf(route.id)
                // A route opened meanwhile has marks of its own on the way.
                state.update { if (it.route?.id == route.id) it.copy(roadMarks = marks) else it }
                forget(route.id)
            }
    }

    private suspend fun marksOf(id: String?): RoadMarks? {
        val kept = id?.let { File(folder, "$it.json") }
        val old = kept?.let { withContext(io) { read(it) } }
        val fresh = old != null && wallClock() - kept.lastModified() < FRESH_FOR_MS
        val asked = if (fresh) null else core.query()?.let { ask(it) }
        // An answer that cannot be read is not kept, and what was kept before stays in use.
        val marks = asked?.let { core.take(it) }
        if (marks != null && kept != null) withContext(io) { write(kept, asked) }
        return marks ?: old?.let { core.take(it) }
    }

    private fun read(file: File): ByteArray? =
        try {
            file.takeIf(File::isFile)?.readBytes()
        } catch (e: IOException) {
            Log.w(TAG, "The marks kept for a route cannot be read", e)
            null
        }

    private fun write(
        file: File,
        bytes: ByteArray,
    ) {
        try {
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("no folder for road marks")
            file.writeBytes(bytes)
        } catch (e: IOException) {
            Log.w(TAG, "The marks of a route cannot be kept", e)
        }
    }

    /** Drops what is kept for routes no longer in the library. Nothing goes before the library is read. */
    private suspend fun forget(open: String?) {
        val keep =
            state.value.saved
                .map { it.id }
                .toSet() + listOfNotNull(open)
        if (state.value.saved.isEmpty()) return
        withContext(io) {
            folder.listFiles()?.filter { it.name.removeSuffix(".json") !in keep }?.forEach { it.delete() }
        }
    }
}
