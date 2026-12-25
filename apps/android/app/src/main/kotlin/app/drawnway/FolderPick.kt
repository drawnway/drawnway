package app.drawnway

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log

private const val TAG = "FolderPick"

/** No list of files is read past this: far more than are ever brought in at once. */
private const val MOST_LISTED = 5_000

/** A folder the driver picked, with the files in it. Folders inside it are not looked into. */
class PickedFolder(
    val name: String?,
    val files: List<Uri>,
)

// The other app's provider is not trusted: any failure of it reaches these calls.
@Suppress("TooGenericExceptionCaught")
internal fun ContentResolver.displayName(uri: Uri): String? =
    try {
        firstText(uri, OpenableColumns.DISPLAY_NAME)
    } catch (e: RuntimeException) {
        Log.w(TAG, "A file has no name (${e.javaClass.simpleName})")
        null
    }

@Suppress("TooGenericExceptionCaught")
internal fun ContentResolver.folderAt(tree: Uri): PickedFolder? =
    try {
        val root = DocumentsContract.getTreeDocumentId(tree)
        val name = firstText(DocumentsContract.buildDocumentUriUsingTree(tree, root), DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        PickedFolder(name, filesIn(tree, root))
    } catch (e: RuntimeException) {
        Log.w(TAG, "A folder could not be listed (${e.javaClass.simpleName})")
        null
    }

private fun ContentResolver.firstText(
    uri: Uri,
    column: String,
): String? =
    query(uri, arrayOf(column), null, null, null)?.use { found ->
        if (found.moveToFirst()) found.getString(0) else null
    }

private fun ContentResolver.filesIn(
    tree: Uri,
    folder: String,
): List<Uri> {
    val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder)
    val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_MIME_TYPE)
    return query(children, columns, null, null, null)
        ?.use { found ->
            buildList {
                while (size < MOST_LISTED && found.moveToNext()) {
                    if (found.getString(1) != DocumentsContract.Document.MIME_TYPE_DIR) {
                        add(DocumentsContract.buildDocumentUriUsingTree(tree, found.getString(0)))
                    }
                }
            }
        }.orEmpty()
}
