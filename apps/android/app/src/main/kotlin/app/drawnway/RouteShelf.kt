package app.drawnway

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

private const val TAG = "RouteShelf"
private val LIBRARY_PROBLEMS = setOf(Problem.Library, Problem.NameTaken)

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

    fun delete(id: String) = change { delete(id).also { shared?.clear() } }

    /** Gives a route kept by an older version its drawing. */
    fun sketch(
        id: String,
        shape: List<Float>,
    ) = change { sketch(id, shape) }

    /** Where the copy handed to another app is kept. It does not outlive its route or the session. */
    @Volatile
    private var shared: File? = null

    private fun File.clear() {
        listFiles()?.forEach(File::delete)
    }

    /** Removes a copy left by an earlier run. */
    fun forgetShared(folder: File) {
        shared = folder
        scope.launch(files) { folder.clear() }
    }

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

    /**
     * Writes a copy of a saved route into [folder] under a name another app recognizes, and
     * returns it. [convert] gives the extension and the bytes to write, which lets the copy be
     * in another format than the file kept. Null when the route is gone or cannot be written.
     */
    suspend fun export(
        id: String,
        folder: File,
        convert: (ByteArray) -> Pair<String, ByteArray>,
    ): File? =
        withContext(files) {
            val (entry, bytes) = open(id) ?: return@withContext null
            try {
                shared = folder
                folder.mkdirs()
                // One shared file at a time: the folder never grows.
                folder.clear()
                val (extension, content) = convert(bytes)
                File(folder, "${shareName(entry.name)}.$extension").apply { writeBytes(content) }
            } catch (e: IOException) {
                Log.w(TAG, "The route could not be copied for sharing (${e.javaClass.simpleName})")
                null
            }
        }

    private fun change(work: RouteLibrary.() -> List<SavedRoute>) {
        scope.launch(files) {
            try {
                val saved = library.work()
                // A change that works takes away the message of the one that failed, and only it.
                state.update { it.copy(saved = saved, problem = it.problem.takeUnless { shown -> shown in LIBRARY_PROBLEMS }) }
            } catch (_: NameTakenException) {
                state.update { it.copy(problem = Problem.NameTaken) }
            } catch (e: IOException) {
                Log.w(TAG, "The route library could not be changed (${e.javaClass.simpleName})")
                state.update { it.copy(problem = Problem.Library) }
            }
        }
    }
}

private const val SHARE_NAME_MAX = 60
private val SPACES = Regex(" +")

/** Accents and vowel signs written as their own character, as Thai, Hindi and decomposed Latin do. */
private fun Char.isCombining() =
    category == CharCategory.NON_SPACING_MARK || category == CharCategory.COMBINING_SPACING_MARK || category == CharCategory.ENCLOSING_MARK

/** A file name made of the route's name: letters, digits, spaces, dashes and underscores only. */
internal fun shareName(name: String?): String {
    val kept = name.orEmpty().map { if (it.isLetterOrDigit() || it.isCombining() || it in " -_") it else ' ' }.joinToString("")
    val short = kept.trim().replace(SPACES, " ").take(SHARE_NAME_MAX)
    return short.trim().ifEmpty { "route" }
}
