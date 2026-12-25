package app.drawnway

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.Log
import java.io.File
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

private const val TAG = "FolderCopies"
private const val KEPT = 5
private const val MIME = "application/octet-stream"
private val COPY_NAME = Regex("""drawnway-copy-\d{8}-\d{6}\.(zip|dwsealed)""")
private const val PREFIX = "drawnway-copy-"
private const val STAMP_LENGTH = 15
private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

/** The name of a copy made at [utc], which sorts by when it was made. */
internal fun copyName(
    utc: LocalDateTime,
    sealed: Boolean,
): String = "$PREFIX${STAMP.format(utc)}.${if (sealed) "dwsealed" else "zip"}"

/** When the copy called [name] was made, in UTC. Null for any other file. */
internal fun copyMadeAt(name: String): LocalDateTime? =
    name.takeIf(COPY_NAME::matches)?.let {
        try {
            LocalDateTime.parse(it.removePrefix(PREFIX).take(STAMP_LENGTH), STAMP)
        } catch (_: DateTimeParseException) {
            null
        }
    }

/**
 * Which files of a folder go once [written] is in it: those of [made], the copies this install
 * wrote, beyond the newest five. A copy of another phone, or from before a reinstall, may be the
 * only one with the routes of its driver, so it is never touched.
 * The one just written stays even if the clock of the phone went back.
 */
internal fun copiesToDrop(
    names: List<String>,
    made: Set<String>,
    written: String,
): List<String> =
    names
        .filter { it != written && it in made && COPY_NAME.matches(it) }
        // By the time in the name, whatever follows it.
        .sortedDescending()
        .drop(KEPT - 1)

/** The folder the driver picked, reached through the app that offers it. */
internal class CopyFolder(
    private val resolver: ContentResolver,
    private val tree: Uri,
) {
    private val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    /** What the folder is called. */
    fun name(): String? =
        resolver.query(root, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { row ->
            if (row.moveToFirst()) row.getString(0) else null
        }

    /**
     * Writes [source] as a new file and only then drops old copies. [writing] keeps the name of
     * the file under way, so that one a killed process left half written is removed next time.
     */
    @Throws(IOException::class)
    fun add(
        source: File,
        name: String,
        leftOver: String?,
        made: Set<String>,
        writing: (String?) -> Unit,
    ) {
        if (leftOver != null) files().filter { it.first == leftOver }.forEach { delete(it.second) }
        writing(name)
        write(source, name)
        writing(null)
        val files = files()
        val old = copiesToDrop(files.map { it.first }, made, name).toHashSet()
        files.filter { it.first in old }.forEach { delete(it.second) }
    }

    private fun write(
        source: File,
        name: String,
    ) {
        val made = DocumentsContract.createDocument(resolver, root, MIME, name) ?: throw IOException("no file was made")
        var whole = false
        try {
            val output = resolver.openOutputStream(made, "wt") ?: throw IOException("no stream")
            output.use { to -> source.inputStream().use { it.copyTo(to) } }
            whole = true
        } finally {
            if (!whole) delete(made)
        }
    }

    /** The names and addresses of what is in the folder. */
    private fun files(): List<Pair<String, Uri>> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val columns = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID)
        val rows = resolver.query(children, columns, null, null, null) ?: throw IOException("the folder did not answer")
        return rows.use {
            buildList {
                while (it.moveToNext()) {
                    val name = it.getString(0) ?: continue
                    add(name to DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(1)))
                }
            }
        }
    }

    // The provider of another app can fail with any exception. A file that stays is only one more.
    @Suppress("TooGenericExceptionCaught")
    private fun delete(file: Uri) {
        try {
            DocumentsContract.deleteDocument(resolver, file)
        } catch (e: IOException) {
            Log.w(TAG, "A file was not removed (${e.javaClass.simpleName})")
        } catch (e: RuntimeException) {
            Log.w(TAG, "A file was not removed (${e.javaClass.simpleName})")
        }
    }
}
