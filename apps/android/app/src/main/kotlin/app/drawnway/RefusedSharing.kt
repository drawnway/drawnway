package app.drawnway

import android.content.ContentResolver
import android.net.Uri
import android.util.Log
import app.drawnway.core.RefusedEntry
import app.drawnway.core.RefusedException
import app.drawnway.core.readRefused
import app.drawnway.core.writeRefused
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

private const val TAG = "Drawnway"

/** Under the folder the app lends files from. The name tells the one who gets it what it is. */
private const val SHARED_LIST = "shared/avoid-list/drawnway-avoid-list.txt"

/** Entries to look over, with what is picked of them. Nothing is shared or added before that. */
internal data class RefusedPicking(
    val entries: List<RefusedEntry>,
    /** By their place in [entries]: a list from elsewhere has numbers of its own. */
    val picked: Set<Int>,
    /** They go out to someone, or came from someone. */
    val sharing: Boolean,
) {
    val chosen: List<RefusedEntry> get() = entries.filterIndexed { index, _ -> index in picked }
}

/** This list with [given] added, and the kind there was no room for, if any. What is there already stays as it is. */
internal fun List<RefusedEntry>.taking(given: List<RefusedEntry>): Pair<List<RefusedEntry>, RefusedKind?> {
    var full: RefusedKind? = null
    val all =
        given.fold(this) { list, entry ->
            when (val addition = list.adding(entry.place, entry.name)) {
                is Addition.Added -> addition.entries.dropLast(1) + addition.entries.last().copy(hours = entry.hours)
                is Addition.SwitchedOn -> addition.entries
                Addition.AlreadyThere -> list
                is Addition.Full -> list.also { full = full ?: addition.kind }
            }
        }
    return all to full
}

/** Gives the list, or a part of it, to someone as a file, and takes one in. Main thread. */
internal class RefusedSharing(
    private val entries: () -> List<RefusedEntry>,
    private val save: (List<RefusedEntry>) -> Boolean,
    private val show: (RefusedScreen) -> Unit,
    private val tell: (RefusedMessage) -> Unit,
) {
    fun share() {
        val all = entries()
        if (all.isNotEmpty()) look(all, sharing = true)
    }

    /** Null for a file that is no list. */
    fun offer(given: List<RefusedEntry>?) {
        if (given == null) {
            tell(RefusedMessage.NotAList)
            return
        }
        val new = given.filter { entries().adding(it.place, it.name) != Addition.AlreadyThere }
        if (new.isEmpty()) tell(RefusedMessage.AlreadyThere) else look(new, sharing = false)
    }

    /** The driver's yes to what is picked. */
    fun add(picking: RefusedPicking) {
        val (all, full) = entries().taking(picking.chosen)
        show(RefusedScreen.Overview)
        tell(
            when {
                !save(all) -> RefusedMessage.NotSaved
                full != null -> RefusedMessage.Full(full)
                else -> RefusedMessage.Saved
            },
        )
    }

    fun pick(
        picking: RefusedPicking,
        index: Int,
    ) {
        val picked = if (index in picking.picked) picking.picked - index else picking.picked + index
        show(RefusedScreen.Pick(picking.copy(picked = picked)))
    }

    private fun look(
        of: List<RefusedEntry>,
        sharing: Boolean,
    ) = show(RefusedScreen.Pick(RefusedPicking(of, of.indices.toSet(), sharing)))
}

/** Writes the list to a file the app can lend. Null when it cannot be written. */
internal suspend fun List<RefusedEntry>.sharedFile(
    cache: File,
    io: CoroutineDispatcher,
): File? =
    withContext(io) {
        try {
            val file = File(cache, SHARED_LIST)
            file.parentFile?.mkdirs()
            file.apply { writeBytes(writeRefused(this@sharedFile)) }
        } catch (e: IOException) {
            Log.w(TAG, "The list could not be written to share (${e.javaClass.simpleName})")
            null
        } catch (e: RefusedException) {
            Log.w(TAG, "The list could not be written to share (${e.javaClass.simpleName})")
            null
        }
    }

/** The list in the file at [uri], or null when it is none. Nothing of it is logged. */
internal suspend fun ContentResolver.readRefusedList(
    uri: Uri,
    io: CoroutineDispatcher,
): List<RefusedEntry>? =
    withContext(io) {
        val bytes = readOrNull(uri) ?: return@withContext null
        try {
            readRefused(bytes.direct())
        } catch (e: RefusedException) {
            Log.w(TAG, "A file is no list (${e.javaClass.simpleName})")
            null
        }
    }
