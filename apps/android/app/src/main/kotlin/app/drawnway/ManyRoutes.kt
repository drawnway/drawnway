package app.drawnway

import android.net.Uri
import android.util.Log
import app.drawnway.core.CoreException
import app.drawnway.core.broughtInRoute
import app.drawnway.core.routeInfo
import app.drawnway.core.routeOfTracks
import app.drawnway.core.routeTracks
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "ManyRoutes"

/** More files than this at once are not a choice of routes but a whole folder taken by mistake. */
internal const val MOST_FILES = 50

/** How bringing in several routes at once ended. */
data class RoutesBrought(
    val added: Int,
    /** The files, or the lines of one, that no route could be made of. */
    val refused: Int,
)

/** One line of a route file, as a route file of its own. */
internal class LineFile(
    val name: String?,
    val bytes: ByteArray,
)

/**
 * Keeps several routes at once: many files, or every line of one. None is opened, since which
 * one to drive was not said: all of them are in the list.
 */
internal class ManyRoutes(
    private val state: MutableStateFlow<UiState>,
    private val scope: CoroutineScope,
    private val read: suspend (Uri) -> ByteArray?,
    /** The routes in a file. None for one that is no route. */
    private val linesOf: suspend (ByteArray) -> List<LineFile>,
    private val keep: suspend (ByteArray, String?) -> Boolean,
) {
    fun openFiles(files: List<Uri>) =
        bring {
            val taken = files.take(MOST_FILES)
            var brought = RoutesBrought(0, files.size - taken.size)
            // One after another: together, large files would not fit in memory.
            for (file in taken) brought += keepAll(read(file)?.let { linesOf(it) }.orEmpty())
            brought
        }

    /** Every line of the file being asked about, under its name or, with none, the one of [labels]. */
    fun openEachTrack(labels: List<String>) {
        val question = state.value.tracks ?: return
        bring {
            val lines = linesOf(question.bytes)
            keepAll(lines.mapIndexed { index, line -> LineFile(line.name ?: labels.getOrNull(index), line.bytes) })
        }
    }

    private suspend fun keepAll(lines: List<LineFile>): RoutesBrought {
        val kept = lines.count { keep(it.bytes, it.name) }
        return if (lines.isEmpty()) RoutesBrought(0, 1) else RoutesBrought(kept, lines.size - kept)
    }

    private fun bring(work: suspend () -> RoutesBrought) {
        val before = state.getAndUpdate { it.loading() ?: it }
        if (before.loading() == null) return
        scope.launch {
            var brought: RoutesBrought? = null
            try {
                brought = work()
            } finally {
                state.update { it.copy(phase = it.phaseWithoutLoad(), brought = brought) }
            }
        }
    }
}

private operator fun RoutesBrought.plus(other: RoutesBrought) = RoutesBrought(added + other.added, refused + other.refused)

internal fun nativeLinesOf(compute: CoroutineDispatcher): suspend (ByteArray) -> List<LineFile> =
    { file ->
        withContext(compute) {
            try {
                val tracks = routeTracks(file.direct())
                if (tracks.isEmpty()) {
                    // A route the app wrote and calculated is a line like any other once it is brought in.
                    val bytes = broughtInRoute(file.direct()) ?: file
                    listOf(LineFile(routeInfo(bytes.direct()).name, bytes))
                } else {
                    tracks.mapIndexed { index, track -> LineFile(track.name, routeOfTracks(file.direct(), index.toUInt())) }
                }
            } catch (e: CoreException) {
                Log.w(TAG, "A file of several was no route (${e.javaClass.simpleName})")
                emptyList()
            }
        }
    }
