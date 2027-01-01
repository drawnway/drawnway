package app.drawnway

import android.util.Log
import app.drawnway.core.CoreException
import app.drawnway.core.broughtInRoute
import app.drawnway.core.routeInfo
import app.drawnway.core.routeOfTracks
import app.drawnway.core.routeTracks
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "ManyRoutes"

/** More files than this at once are not a choice of routes but a whole disk taken by mistake. */
internal const val MOST_FILES = 200

/** How bringing in several routes at once ended. */
data class RoutesBrought(
    val added: Int,
    /** The files, or the lines of one, that no route could be made of. */
    val refused: Int,
    /** Of [added], the ones that were in the list before. None is kept twice. */
    val known: Int = 0,
    /** The names of the files that could not be read, when they are known. */
    val failed: List<String> = emptyList(),
    /** The files past [MOST_FILES], which were not looked at. */
    val left: Int = 0,
)

/** How far bringing in several files has come. */
data class BringProgress(
    val done: Int,
    val total: Int,
    val stopping: Boolean = false,
)

/** The lines of a file, and whether it holds [more] than are read. */
internal class FileLines(
    val lines: List<LineFile>,
    val more: Boolean = false,
)

/** One line of a route file, as a route file of its own. */
internal class LineFile(
    val name: String?,
    val bytes: ByteArray,
)

/**
 * Keeps several routes at once: many files, or every line of one. None is opened, since which
 * one to drive was not said: all of them are in the list. [F] is what names a file, a `Uri` in
 * the app.
 */
internal class ManyRoutes<F>(
    private val state: MutableStateFlow<UiState>,
    private val scope: CoroutineScope,
    private val read: suspend (F) -> ByteArray?,
    /** The routes in a file. None for one that is no route. */
    private val linesOf: suspend (ByteArray) -> FileLines,
    /** Keeps a route under a name, in a folder of the list or in none. */
    private val keep: suspend (ByteArray, String?, String?) -> Boolean,
    /** The name of a file, as its app tells it. */
    private val nameOf: suspend (F) -> String? = { null },
) {
    private val current = MutableStateFlow<BringProgress?>(null)

    /** Null while no files are being brought in. */
    val progress: StateFlow<BringProgress?> = current.asStateFlow()

    /** The file under way is finished, and no other is begun. What came in stays. */
    fun stop() = current.update { it?.copy(stopping = true) }

    fun openFiles(
        files: List<F>,
        folder: String? = null,
    ) = bring {
        val taken = files.take(MOST_FILES)
        val into = folder?.let(::folderNamed)
        var brought = RoutesBrought(0, 0, left = files.size - taken.size)
        current.value = BringProgress(0, taken.size)
        // One after another: together, large files would not fit in memory.
        for ((index, file) in taken.withIndex()) {
            if (current.value?.stopping == true) break
            current.update { it?.copy(done = index) }
            brought += keepFile(file, into)
        }
        brought
    }

    /** Every line of the file being asked about, under its name or, with none, the one of [labels]. */
    fun openEachTrack(labels: List<String>) {
        val question = state.value.tracks ?: return
        bring {
            val found = linesOf(question.bytes)
            val named = found.lines.mapIndexed { index, line -> LineFile(line.name ?: labels.getOrNull(index), line.bytes) }
            val brought = keepAll(named, folder = null)
            if (named.isEmpty() || found.more) brought.copy(refused = brought.refused + 1) else brought
        }
    }

    /** The folder of the list that has this name whatever its case, or a new one. */
    private fun folderNamed(name: String): String? {
        val clean = cleanName(name) ?: return null
        return state.value.saved.firstNotNullOfOrNull { route -> route.folder?.name?.takeIf { it.equals(clean, ignoreCase = true) } }
            ?: clean
    }

    private suspend fun keepFile(
        file: F,
        folder: String?,
    ): RoutesBrought {
        val found = read(file)?.let { linesOf(it) } ?: FileLines(emptyList())
        val lines = found.lines
        // A line with no name of its own takes that of the file, or the list could not tell them apart.
        val unnamed = lines.isEmpty() || lines.any { it.name == null }
        val fileName = if (unnamed) nameOf(file)?.substringBeforeLast('.')?.let(::cleanName) else null
        val brought = keepAll(lines.map { LineFile(it.name ?: fileName, it.bytes) }, folder)
        if (lines.isNotEmpty() && !found.more && brought.refused == 0) return brought
        val told = fileName ?: nameOf(file) ?: lines.firstNotNullOfOrNull { it.name }
        return brought.copy(refused = 1, failed = listOfNotNull(told))
    }

    private suspend fun keepAll(
        lines: List<LineFile>,
        folder: String?,
    ): RoutesBrought {
        var added = 0
        var known = 0
        for (line in lines) {
            val before = state.value.saved.size
            if (!keep(line.bytes, line.name, folder)) continue
            added++
            // The library keeps a route it has once: a list that did not grow had it already.
            if (before > 0 && state.value.saved.size == before) known++
        }
        return RoutesBrought(added, lines.size - added, known)
    }

    private fun bring(work: suspend () -> RoutesBrought) {
        val before = state.getAndUpdate { it.loading() ?: it }
        if (before.loading() == null) return
        scope.launch {
            var brought: RoutesBrought? = null
            try {
                brought = work()
            } finally {
                current.value = null
                state.update { it.copy(phase = it.phaseWithoutLoad(), brought = brought) }
            }
        }
    }
}

private operator fun RoutesBrought.plus(other: RoutesBrought) =
    RoutesBrought(added + other.added, refused + other.refused, known + other.known, failed + other.failed, left + other.left)

internal fun nativeLinesOf(compute: CoroutineDispatcher): suspend (ByteArray) -> FileLines =
    { file ->
        withContext(compute) {
            try {
                val tracks = routeTracks(file.direct())
                if (tracks.isEmpty()) {
                    // A route the app wrote and calculated is a line like any other once it is brought in.
                    val bytes = broughtInRoute(file.direct()) ?: file
                    FileLines(listOf(LineFile(routeInfo(bytes.direct()).name, bytes)))
                } else {
                    val lines = tracks.mapIndexed { index, track -> LineFile(track.name, routeOfTracks(file.direct(), index.toUInt())) }
                    FileLines(lines, more = hasLine(file, tracks.size))
                }
            } catch (e: CoreException) {
                Log.w(TAG, "A file of several was no route (${e.javaClass.simpleName})")
                FileLines(emptyList())
            }
        }
    }

private fun hasLine(
    file: ByteArray,
    index: Int,
): Boolean =
    try {
        routeOfTracks(file.direct(), index.toUInt())
        true
    } catch (_: CoreException) {
        false
    }

internal fun manyRoutesOf(
    state: MutableStateFlow<UiState>,
    scope: CoroutineScope,
    loader: RouteLoader,
    compute: CoroutineDispatcher,
) = ManyRoutes(
    state,
    scope,
    loader::readPicked,
    nativeLinesOf(compute),
    { file, name, folder -> loader.restore(file, name, folder?.let { InFolder(it) }) },
    loader::nameOfPicked,
)
