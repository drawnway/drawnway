package app.drawnway

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.text.Collator
import java.text.Normalizer
import java.util.Locale

private const val INDEX = "index.tsv"

/** Next to a route file, its corrected version for each way it is driven. */
private const val FIXED_SUFFIX = ".fixed"
private const val FIXED_BACK_SUFFIX = ".fixed-back"

/** Next to a corrected version, the list of refused places it was made for. */
private const val MARK_SUFFIX = "-list"

/** Next to a corrected version, there when the driver went back to the line as drawn. */
private const val SET_ASIDE_SUFFIX = "-aside"

/** Next to a route file, what the driver chose to drive as drawn, for each way. */
private const val ANSWERS_SUFFIX = ".answers"
private const val ANSWERS_BACK_SUFFIX = ".answers-back"

/** Next to a route the driver changed: its id is that of the file it was before. */
private const val CHANGED_SUFFIX = ".changed"

/** All that is kept beside a route and speaks of the line it has now. */
private val BESIDE_LINE =
    listOf(FIXED_SUFFIX, FIXED_BACK_SUFFIX, ANSWERS_SUFFIX, ANSWERS_BACK_SUFFIX)
        .flatMap { listOf(it, it + MARK_SUFFIX, it + SET_ASIDE_SUFFIX) }
private const val ID_BYTES = 16
private const val ID_CHARS = ID_BYTES * 2
private const val HEX = "0123456789abcdef"

/** One writer at a time in this process, whichever object asks. */
private val CHANGES = Any()
internal const val MAX_NAME_CHARS = 120

/**
 * The routes the user imported, kept as the original files in the app's private storage with a
 * small index next to them. A route is identified by its content, so importing the same file
 * twice keeps one entry. Every call reads or writes files: call it off the main thread.
 *
 * Changes take one lock for the whole process, so a library object that outlives its owner
 * cannot write an old index over the change of the next one.
 */
internal class RouteLibrary(
    private val folder: File,
) {
    /**
     * Newest first. An unreadable index shows as an empty library, never a crash. Files the
     * index does not name are removed: a copy whose entry was never written, or one that a
     * delete left behind, must not stay on the device where nobody can see it.
     */
    fun list(): List<SavedRoute> =
        synchronized(CHANGES) {
            try {
                readIndex().also(folder::sweep)
            } catch (_: IOException) {
                emptyList()
            }
        }

    /**
     * What every change starts from. It throws when the index cannot be read, so a change never
     * writes an empty list over routes that are still there.
     */
    @Throws(IOException::class)
    private fun readIndex(): List<SavedRoute> {
        val index = File(folder, INDEX)
        if (!index.isFile) return emptyList()
        return index
            .readLines()
            .mapNotNull(::parseEntry)
            .filter { File(folder, it.id).isFile }
            .map { it.copy(shape = folder.readSketch(it.id)) }
            .sortedByDescending { it.addedAtMillis }
    }

    /**
     * Keeps the file and returns the list with it first. An existing entry keeps its name. The routes of [instead] go:
     * this one takes their place, and the name too. One changed since it was read stays,
     * and so does one whose line the driver changed.
     */
    @Throws(IOException::class)
    fun add(
        bytes: ByteArray,
        route: LoadedRoute,
        nowMillis: Long,
        via: String? = null,
        spare: Boolean = false,
        instead: () -> List<SavedRoute> = { emptyList() },
    ): List<SavedRoute> =
        synchronized(CHANGES) {
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("no route folder")
            val before = readIndex()
            val id = folder.idFor(bytes, before)
            val known = before.firstOrNull { it.id == id }
            val gone =
                instead().let { read -> before.filter { now -> read.any(now::isAsItWas) && !folder.isChanged(now.id) } }.map { it.id }
            val others = before.filterNot { it.id == id || it.id in gone }
            if (known == null) File(folder, id).writeAtomically(bytes)
            val shape = known?.shape?.ifEmpty { null } ?: folder.writeSketch(id, sketchOf(route.line))
            // The name of a known entry is the user's, also when they cleared it. Two routes with
            // one name cannot be told apart in the list, so a new one gets a number. One of a trip
            // is not there to stay: it neither gets a number nor costs another its name.
            val name =
                if (known == null ||
                    id in gone
                ) {
                    uniqueName(route.name, if (spare) emptyList() else others.filterNot { it.spare }.mapNotNull { it.name })
                } else {
                    known.name
                }
            val entry =
                route
                    .entry(id, name, nowMillis, shape, known?.folder)
                    .copy(
                        endStreet = others.streetFor(route.endStreet, name, known, spare),
                        via = via?.let(::cleanName) ?: known?.via,
                        renamed = known?.renamed == true,
                        spare = spare && known?.spare != false,
                    )
            // Written first: closed half way, the files with no entry are swept away with the next reading.
            write(listOf(entry) + others).also { (gone - id).forEach(folder::wipe) }
        }

    /** The original file, or null when it is gone. */
    fun bytes(id: String): ByteArray? {
        val file = folder.route(id) ?: return null
        return try {
            file.readBytes()
        } catch (_: IOException) {
            null
        }
    }

    /** Writes the file of a route again. It keeps its entry, so its name and what is beside it stay. */
    @Throws(IOException::class)
    fun rewrite(
        id: String,
        bytes: ByteArray,
    ) = synchronized(CHANGES) {
        (folder.route(id) ?: throw IOException("the route is gone")).writeAtomically(bytes)
    }

    /**
     * Puts another line under a route the driver changed, with its new name. What was worked
     * out for the line before goes: its corrected versions and the answers about them.
     */
    @Throws(IOException::class)
    fun replace(
        id: String,
        bytes: ByteArray,
        route: LoadedRoute,
    ): List<SavedRoute> =
        synchronized(CHANGES) {
            val current = readIndex()
            val before = bytes(id) ?: throw IOException("the route is gone")
            // Gone first: closed half way, the app must not open the new line on the correction of the old.
            BESIDE_LINE.forEach { File(folder, id + it).delete() }
            keepBeside(id, CHANGED_SUFFIX, ByteArray(0))
            rewrite(id, bytes)
            val name = uniqueName(route.name, current.filterNot { it.id == id || it.spare }.mapNotNull { it.name })
            try {
                val shape = folder.writeSketch(id, sketchOf(route.line))
                write(
                    current.map {
                        if (it.id == id) route.entry(id, name, it.addedAtMillis, shape, it.folder) else it
                    },
                )
            } catch (e: IOException) {
                // The driver is told that nothing was saved, so nothing is.
                rewrite(id, before)
                throw e
            }
        }

    /**
     * Puts [now] in the place of the corrected version [was], still for the list it was corrected by.
     * False, with nothing written, when another one was kept since [was] was read.
     */
    @Throws(IOException::class)
    fun swapFixed(
        id: String,
        reversed: Boolean,
        was: ByteArray,
        now: ByteArray,
    ): Boolean =
        synchronized(CHANGES) {
            val same = fixed(id, reversed).contentEquals(was)
            if (same) keepBeside(id, if (reversed) FIXED_BACK_SUFFIX else FIXED_SUFFIX, now)
            same
        }

    /** Keeps the corrected version of a route beside it. The route's own file is not touched. */
    @Throws(IOException::class)
    fun keepFixed(
        id: String,
        reversed: Boolean,
        bytes: ByteArray,
        listMark: String,
    ) = synchronized(CHANGES) {
        val name = if (reversed) FIXED_BACK_SUFFIX else FIXED_SUFFIX
        // Gone first: a crash in between leaves a line with no mark, never one with the mark of another.
        File(folder, id + name + MARK_SUFFIX).delete()
        keepBeside(id, name, bytes)
        keepBeside(id, name + MARK_SUFFIX, listMark.toByteArray())
        File(folder, id + name + SET_ASIDE_SUFFIX).delete()
    }

    /** Remembers which version of a route the driver left it on. */
    @Throws(IOException::class)
    fun choose(
        id: String,
        reversed: Boolean,
        corrected: Boolean,
    ) = synchronized(CHANGES) {
        val aside = (if (reversed) FIXED_BACK_SUFFIX else FIXED_SUFFIX) + SET_ASIDE_SUFFIX
        if (corrected) File(folder, id + aside).delete() else keepBeside(id, aside, ByteArray(0))
    }

    /** The corrected version when the driver left the route on it, or null when the line as drawn is the one to open. */
    fun chosen(
        id: String,
        reversed: Boolean,
    ): ByteArray? =
        synchronized(CHANGES) {
            val aside = (if (reversed) FIXED_BACK_SUFFIX else FIXED_SUFFIX) + SET_ASIDE_SUFFIX
            if (File(folder, id + aside).exists()) null else fixed(id, reversed)
        }

    fun fixedMark(
        id: String,
        reversed: Boolean,
    ): String? = folder.readBeside(id, (if (reversed) FIXED_BACK_SUFFIX else FIXED_SUFFIX) + MARK_SUFFIX)?.decodeToString()

    /** The corrected version of a route, or null when there is none. */
    fun fixed(
        id: String,
        reversed: Boolean,
    ): ByteArray? = folder.readBeside(id, if (reversed) FIXED_BACK_SUFFIX else FIXED_SUFFIX)

    @Throws(IOException::class)
    fun keepAnswers(
        id: String,
        reversed: Boolean,
        bytes: ByteArray,
    ) = keepBeside(id, if (reversed) ANSWERS_BACK_SUFFIX else ANSWERS_SUFFIX, bytes)

    fun answers(
        id: String,
        reversed: Boolean,
    ): ByteArray? = folder.readBeside(id, if (reversed) ANSWERS_BACK_SUFFIX else ANSWERS_SUFFIX)

    private fun keepBeside(
        id: String,
        suffix: String,
        bytes: ByteArray,
    ) = synchronized(CHANGES) {
        if (folder.route(id) == null) throw IOException("the route is gone")
        File(folder, id + suffix).writeAtomically(bytes)
    }

    /** @throws NameTakenException when another route already has the name. */
    @Throws(IOException::class)
    fun rename(
        id: String,
        name: String,
    ): List<SavedRoute> =
        synchronized(CHANGES) {
            val clean = cleanName(name)
            val current = readIndex()
            // The name it already has is not refused, nor is one that only a route of a trip has.
            val others = current.filterNot { it.spare || it.id == id }.mapNotNull(SavedRoute::name)
            val isNew = current.none { it.id == id && it.name == clean }
            if (isNew && others.any { it.equals(clean, ignoreCase = true) }) throw NameTakenException()
            write(current.map { if (it.id == id) it.copy(name = clean, renamed = true, spare = false) else it })
        }

    @Throws(IOException::class)
    fun delete(id: String): List<SavedRoute> =
        synchronized(CHANGES) {
            // The file goes first. If it cannot go, the entry stays and the delete can be tried
            // again. If the index write fails after it, the entry has no file and is not listed.
            val file = folder.route(id)
            if (file != null && !file.delete() && file.exists()) throw IOException("could not delete the route file")
            folder.wipe(id)
            write(readIndex().filterNot { it.id == id })
        }

    /** Draws a route that was kept before drawings were. A route that is gone changes nothing. */
    @Throws(IOException::class)
    fun sketch(
        id: String,
        shape: List<Float>,
    ): List<SavedRoute> =
        synchronized(CHANGES) {
            if (folder.route(id) != null) folder.writeSketch(id, shape)
            readIndex()
        }

    /** Changes what the list says of the routes, and nothing of their files. */
    @Throws(IOException::class)
    fun arrange(change: List<SavedRoute>.() -> List<SavedRoute>): List<SavedRoute> =
        synchronized(CHANGES) {
            val current = readIndex()
            // A route of a trip that the driver put in a folder is theirs from then on.
            val folders = current.associate { it.id to it.folder }
            val changed = current.change().map { if (it.spare && it.folder != folders[it.id]) it.copy(spare = false) else it }
            if (changed == current) current else write(changed)
        }

    private fun write(routes: List<SavedRoute>): List<SavedRoute> {
        val lines =
            routes.joinToString(separator = "\n", transform = SavedRoute::line)
        File(folder, INDEX).writeAtomically(lines.toByteArray())
        return routes
    }
}

/** The routes in the order the user chose. Routes with no name come after the named ones. */
internal fun List<SavedRoute>.inOrder(
    order: RouteOrder,
    collator: Collator,
): List<SavedRoute> =
    when (order) {
        RouteOrder.Newest -> sortedByDescending { it.addedAtMillis }
        RouteOrder.Name -> sortedWith(compareBy(nullsLast(collator)) { it.title })
        RouteOrder.Length -> sortedBy { it.lengthMeters }
    }

/** Another route already has the name asked for. */
internal class NameTakenException : IOException("name taken")

/** Marks that turn the order of the letters around or break the line. A name from outside could pass for another with them. */
private val MISLEADING = setOf('\u061C', '\u200E', '\u200F', '\u2028', '\u2029') + ('\u202A'..'\u202E') + ('\u2066'..'\u2069')

/** A name fit for one line of the index and of the list: no control characters, bounded. */
internal fun cleanName(name: String): String? =
    name
        .filterNot { it.isISOControl() || it in MISLEADING }
        .trim()
        .let { wholeText(it, MAX_NAME_CHARS) }
        .ifEmpty { null }

/** Writes beside the target and renames, so a crash never leaves half a file under its name. */
internal fun File.writeAtomically(bytes: ByteArray) {
    // A name of its own: two writes of one file at once must not take each other's half.
    val temporary = File.createTempFile("$name.", ".tmp", parentFile)
    try {
        temporary.writeBytes(bytes)
        if (!temporary.renameTo(this)) throw IOException("could not replace $name")
    } finally {
        // Gone already after a rename. After a failure, such as a full disk, it must not stay.
        temporary.delete()
    }
}

/**
 * The routes whose name holds [query], whatever the case and the accents: "sao" finds "São".
 * A blank query keeps every route, also the ones with no name.
 */
internal fun List<SavedRoute>.named(query: String): List<SavedRoute> {
    val wanted = searchKey(query)
    if (wanted.isEmpty()) return this
    return filter { route -> listOfNotNull(route.title, route.name).any { wanted in searchKey(it) } }
}

/** A name as the search compares it: no accents, one case, no space around it. */
internal fun searchKey(text: String): String =
    Normalizer
        .normalize(text.trim(), Normalizer.Form.NFD)
        .filterNot { it.category == CharCategory.NON_SPACING_MARK }
        .lowercase(Locale.ROOT)

/** The file of a route. Ids are hex digests, which also keeps a made-up id from naming a path outside the folder. */
private fun File.route(id: String): File? = if (id.length == ID_CHARS && id.all { it in HEX }) File(this, id).takeIf(File::isFile) else null

/** What is kept beside a saved route under a [suffix], or null when there is none or it cannot be read. */
private fun File.readBeside(
    id: String,
    suffix: String,
): ByteArray? {
    if (route(id) == null) return null
    return try {
        File(this, id + suffix).takeIf(File::isFile)?.readBytes()
    } catch (_: IOException) {
        null
    }
}

/** Whether the driver changed the line of a route. */
private fun File.isChanged(id: String): Boolean = File(this, id + CHANGED_SUFFIX).exists()

/** Removes a route from this folder, with all that is kept beside it. */
private fun File.wipe(id: String) = (BESIDE_LINE + SKETCH_SUFFIX + CHANGED_SUFFIX + "").forEach { File(this, id + it).delete() }

/** Removes from this folder the files that belong to none of [routes]. */
private fun File.sweep(routes: List<SavedRoute>) {
    val named = routes.mapTo(HashSet()) { it.id }
    listFiles { file -> file.name != INDEX && (file.name.substringBefore('.') !in named || file.name.endsWith(".tmp")) }
        ?.forEach { it.delete() }
}

/**
 * The id for a file brought in. That of the one of [routes] with the same file, which its id does
 * not tell: a file written again keeps the id of its first content. Else that of its content,
 * unless the route kept under it was changed since. The file is then another route, and the
 * changed one stays as it is.
 */
private fun File.idFor(
    bytes: ByteArray,
    routes: List<SavedRoute>,
): String {
    fun idOf(bytes: ByteArray): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(bytes)
            .take(ID_BYTES)
            .joinToString("") { "%02x".format(it) }
    // One that cannot be read holds something else, as far as can be told, and keeps no other out.
    val holds = { id: String -> route(id)?.length() == bytes.size.toLong() && readBeside(id, "").contentEquals(bytes) }
    val fits = { id: String -> !isChanged(id) || holds(id) }
    return routes.firstOrNull { holds(it.id) }?.id
        ?: idOf(bytes).takeIf(fits)
        ?: generateSequence(1) { it + 1 }.map { idOf(bytes + it.toByte()) }.first(fits)
}
