package app.drawnway

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

private const val TAG = "RouteShelf"
private val LIBRARY_PROBLEMS = setOf(Problem.Library, Problem.NameTaken)

/** A route a trip left behind goes after a month. */
private const val SPARES_KEPT_MS = 30L * 24 * 60 * 60 * 1_000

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
    /** Where the copies handed to other apps are kept. The file provider serves this folder. */
    private val shared: File,
    internal val fits: CorrectionFits = CorrectionFits({ state.value.refusedNow() }),
) {
    private val files = io.limitedParallelism(1)

    /** Reads the list. The route [resumable] is the one of a trip to take up again. */
    fun load(
        resumable: String? = null,
        nowMillis: Long = System.currentTimeMillis(),
    ) = change {
        try {
            sweep(resumable, before = nowMillis - SPARES_KEPT_MS)
        } catch (_: IOException) {
            list()
        }
    }

    fun rename(
        id: String,
        name: String,
    ) = change { rename(id, name) }

    fun delete(id: String) =
        change {
            try {
                delete(id)
            } finally {
                // Also when the library fails half way: a route that is gone must not be served on.
                shared.forget { it.name.startsWith(id) }
            }
        }

    /** Gives a route kept by an older version its drawing. */
    fun sketch(
        id: String,
        shape: List<Float>,
    ) = change { sketch(id, shape) }

    /**
     * The number of turns the core counts on the open route [load], once it knows its roads. The
     * list is told too, so that it shows the number the driver saw before starting.
     */
    fun counted(
        load: ULong,
        turns: Int,
    ) {
        val open = state.value.route?.takeIf { it.load == load } ?: return
        if (open.turns != turns) {
            state.update { s -> s.route?.takeIf { it.load == load }?.let { s.copy(route = it.copy(turns = turns)) } ?: s }
        }
        // Driven backwards or corrected a route can have another number of turns. The list shows it as it was saved.
        val id = open.id?.takeUnless { open.reversed || open.corrected } ?: return
        if (state.value.saved.any { it.id == id && it.turns != turns }) change { count(id, turns) }
    }

    /** Removes the copies old enough that the app they were handed to has read them. */
    fun forgetOldShared(nowMillis: Long = System.currentTimeMillis()) {
        scope.launch(files) { shared.forget { nowMillis - it.lastModified() > SHARED_KEPT_MS } }
    }

    /** The file of a saved route alone, which reads nothing else of the library. */
    suspend fun bytes(id: String): ByteArray? = withContext(files) { library.bytes(id) }

    /** Puts other bytes under a saved route: the same line, with something written beside it. */
    suspend fun rewrite(
        id: String,
        bytes: ByteArray,
    ): Boolean =
        withContext(files) {
            try {
                library.rewrite(id, bytes)
                settle(setOf(id))
                true
            } catch (e: IOException) {
                Log.w(TAG, "A route was not written again (${e.javaClass.simpleName})")
                false
            } finally {
                shared.forget { it.name.startsWith(id) }
            }
        }

    /** As [RouteLibrary.swapFixed]. Null when it could not be written. */
    suspend fun swapFixed(
        id: String,
        reversed: Boolean,
        was: ByteArray,
        now: ByteArray,
    ): Boolean? =
        withContext(files) {
            try {
                library.swapFixed(id, reversed, was, now)
            } catch (e: IOException) {
                Log.w(TAG, "A corrected route was not written again (${e.javaClass.simpleName})")
                null
            } finally {
                shared.forget { it.name.startsWith(id) }
            }
        }

    suspend fun fixed(
        id: String,
        reversed: Boolean,
        /** Only when the driver left the route on it. */
        ifChosen: Boolean = false,
    ): ByteArray? = withContext(files) { if (ifChosen) library.chosen(id, reversed) else library.fixed(id, reversed) }

    suspend fun keepFixed(
        id: String,
        reversed: Boolean,
        bytes: ByteArray,
        listMark: String,
    ): Boolean =
        withContext(files) {
            try {
                library.keepFixed(id, reversed, bytes, listMark)
                true
            } catch (e: IOException) {
                Log.w(TAG, "The corrected route was not kept (${e.javaClass.simpleName})")
                false
            }
        }

    /** As [RouteLibrary.choose]. Not written, the route only opens on the other version next time. */
    suspend fun choose(
        id: String,
        reversed: Boolean,
        corrected: Boolean,
    ) = withContext(files) {
        try {
            library.choose(id, reversed, corrected)
        } catch (e: IOException) {
            Log.w(TAG, "The version chosen was not kept (${e.javaClass.simpleName})")
        }
    }

    suspend fun fixedMark(
        id: String,
        reversed: Boolean,
    ): String? = withContext(files) { library.fixedMark(id, reversed) }

    suspend fun answers(
        id: String,
        reversed: Boolean,
    ): ByteArray? = withContext(files) { library.answers(id, reversed) }

    suspend fun keepAnswers(
        id: String,
        reversed: Boolean,
        bytes: ByteArray,
    ): Boolean =
        withContext(files) {
            try {
                library.keepAnswers(id, reversed, bytes)
                true
            } catch (e: IOException) {
                Log.w(TAG, "The answer about a route was not kept (${e.javaClass.simpleName})")
                false
            }
        }

    /** Puts another line under a saved route. False when it could not be written, and the old one may still be there. */
    suspend fun replace(
        id: String,
        bytes: ByteArray,
        route: LoadedRoute,
    ): Boolean =
        withContext(files) {
            try {
                val saved = library.replace(id, bytes, route)
                state.update { it.copy(saved = saved) }
                true
            } catch (e: IOException) {
                Log.w(TAG, "A changed route was not kept (${e.javaClass.simpleName})")
                false
            } finally {
                shared.forget { it.name.startsWith(id) }
            }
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
        via: String? = null,
        /** Of a trip that calculated its route again. */
        spare: Boolean = false,
        /** Whose place it takes in the list. */
        instead: () -> List<SavedRoute> = { emptyList() },
    ): SavedRoute? =
        withContext(files) {
            try {
                val before = state.value.saved
                val saved = library.add(bytes, route, System.currentTimeMillis(), via, spare, instead)
                state.update { it.copy(saved = saved) }
                // Only of the ones it took the place of: with the same file again, the route is still there.
                val gone = before.map { it.id } - saved.mapTo(HashSet()) { it.id }
                if (gone.isNotEmpty()) shared.forget { file -> gone.any(file.name::startsWith) }
                saved.firstOrNull()
            } catch (e: IOException) {
                Log.w(TAG, "The route was not kept in the library (${e.javaClass.simpleName})")
                null
            }
        }

    /**
     * Writes a copy of a saved route under a name another app recognizes, and returns it.
     * [convert] gives the extension and the bytes to write, which lets the copy be in another
     * format than the file kept. Null when the route is gone or cannot be written.
     *
     * Each copy gets a folder of its own, so two routes with the same name never share a file
     * and a copy still waiting to be read is not replaced by the next one.
     */
    suspend fun export(
        id: String,
        convert: (ByteArray) -> Pair<String, ByteArray>,
    ): File? =
        withContext(files) {
            val (entry, bytes) = inUse(id) ?: return@withContext null
            try {
                shared.forget { System.currentTimeMillis() - it.lastModified() > SHARED_KEPT_MS }
                val folder = File(shared, "$id-${UUID.randomUUID()}")
                if (!folder.mkdirs()) throw IOException("could not make the folder of the shared copy")
                val (extension, content) = convert(bytes)
                File(folder, "${shareName(entry.title)}.$extension").apply { writeBytes(content) }
            } catch (e: IOException) {
                Log.w(TAG, "The route could not be copied for sharing (${e.javaClass.simpleName})")
                null
            }
        }

    internal fun change(work: RouteLibrary.() -> List<SavedRoute>) {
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

/** How long a shared copy stays: long enough for a chat app to send it, also when it waits for a network. */
private const val SHARED_KEPT_MS = 24 * 60 * 60 * 1000L
private val SPACES = Regex(" +")

/**
 * A saved route as the driver drives it: with the corrected line when that is the one chosen
 * and it was made for the streets avoided now, as when the route is opened.
 * What is sent, cut, joined or compared is this one. Null when the route is gone.
 */
internal suspend fun RouteShelf.inUse(id: String): Pair<SavedRoute, ByteArray>? =
    open(id)?.let { (entry, drawn) ->
        entry to (chosenLine(id, reversed = false) ?: drawn)
    }

/** The corrected line, when it is the one chosen and was made for the streets avoided now. */
internal suspend fun RouteShelf.chosenLine(
    id: String,
    reversed: Boolean,
): ByteArray? =
    fixed(id, reversed, ifChosen = true)?.takeIf { line ->
        val mark = fixedMark(id, reversed)
        withContext(Dispatchers.Default) { fits(mark, line) }
    }

/** Accents and vowel signs written as their own character, as Thai, Hindi and decomposed Latin do. */
private fun Char.isCombining() =
    category == CharCategory.NON_SPACING_MARK || category == CharCategory.COMBINING_SPACING_MARK || category == CharCategory.ENCLOSING_MARK

/** A file name made of the route's name: letters, digits, spaces, dashes and underscores only. */
internal fun shareName(name: String?): String {
    val kept = name.orEmpty().map { if (it.isLetterOrDigit() || it.isCombining() || it in " -_") it else ' ' }.joinToString("")
    val short = kept.trim().replace(SPACES, " ").take(SHARE_NAME_MAX)
    return short.trim().ifEmpty { "route" }
}

/** Removes the copies in this folder that [gone] picks. Each copy sits in a folder of its own. */
private fun File.forget(gone: (File) -> Boolean) {
    for (copy in listFiles()?.filter(gone).orEmpty()) {
        if (!copy.deleteRecursively()) Log.w(TAG, "A shared copy could not be removed and is tried again later")
    }
}

/** What goes when every saved route is deleted: all but the one open, which a trip may be following. */
internal fun UiState.routesToDelete(): List<String> = saved.map { it.id }.filter { it != route?.id }
