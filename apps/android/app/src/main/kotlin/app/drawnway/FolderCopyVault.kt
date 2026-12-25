package app.drawnway

import android.content.Context
import java.io.File
import java.io.IOException
import java.util.Base64

private const val STORE = "folder_copy"
private const val KEY_ALIAS = "drawnway.folder_copy"
private const val KEY_TREE = "tree"
private const val KEY_NAME = "name"
private const val KEY_ON = "on"
private const val KEY_SECRET = "key"
private const val KEY_WRITING = "writing"
private const val KEY_MADE = "made"
private const val KEY_PRINT = "print"
private const val KEY_PARTLY = "partly"
private const val KEY_PROBLEM = "problem"

/** More names than the folder ever holds of this install, the few it failed to remove included. */
private const val MADE_KEPT = 20

/** Why the last copy did not reach the folder. */
enum class FolderProblem {
    /** The folder is gone, or the app that offers it refuses. */
    Folder,

    /** The copy could not be made on the phone. */
    Copy,

    /** The phone could not keep or read the key, so nothing is written rather than written open. */
    Key,
}

/** The folder picked, the switch and the key. A store of its own, which no backup takes. */
internal class FolderCopyVault(
    private val disk: TrackerDisk,
    private val box: SecretBox,
) {
    val tree: String? get() = disk.read(KEY_TREE)
    val name: String? get() = disk.read(KEY_NAME)
    val on: Boolean get() = tree != null && disk.read(KEY_ON) == true.toString()

    /** Whether the copies are to be encrypted, even when the key cannot be read just now. */
    val sealing: Boolean get() = !disk.read(KEY_SECRET).isNullOrEmpty()

    fun key(): ByteArray? {
        val sealed =
            try {
                disk.read(KEY_SECRET)?.takeIf { it.isNotEmpty() }?.let { Base64.getDecoder().decode(it) }
            } catch (_: IllegalArgumentException) {
                null
            }
        return sealed?.let(box::open)
    }

    /** Replaces the whole setup and turns it on. False, with nothing changed, when the key cannot be kept. */
    fun keep(
        tree: String,
        name: String,
        key: ByteArray?,
    ): Boolean {
        val secret = if (key == null) "" else box.seal(key)?.let { Base64.getEncoder().encodeToString(it) } ?: return false
        val before = if (tree == this.tree) made else emptyList()
        disk.clear()
        made = before
        disk.write(mapOf(KEY_TREE to tree, KEY_NAME to name, KEY_ON to true.toString(), KEY_SECRET to secret))
        return true
    }

    /** The next copies are written open. Those already made still ask for the recovery code. */
    fun unseal() = disk.write(mapOf(KEY_SECRET to ""))

    fun turn(on: Boolean) = disk.write(mapOf(KEY_ON to on.toString()))

    /** The file being written to the folder, until it is whole. */
    var writing: String?
        get() = disk.read(KEY_WRITING)?.takeIf { it.isNotEmpty() }
        set(value) = disk.write(mapOf(KEY_WRITING to value.orEmpty()))

    /** The names of the copies this install wrote to the folder, the newest last. Only these may be removed. */
    var made: List<String>
        get() =
            disk
                .read(KEY_MADE)
                ?.split('\n')
                ?.filter { it.isNotEmpty() }
                .orEmpty()
        set(value) = disk.write(mapOf(KEY_MADE to value.takeLast(MADE_KEPT).joinToString("\n")))

    /** What the routes and choices added up to when the last copy was made. */
    var print: String?
        get() = disk.read(KEY_PRINT)
        set(value) = disk.write(mapOf(KEY_PRINT to value.orEmpty()))

    var partly: Boolean
        get() = disk.read(KEY_PARTLY) == true.toString()
        set(value) = disk.write(mapOf(KEY_PARTLY to value.toString()))

    var problem: FolderProblem?
        get() = disk.read(KEY_PROBLEM)?.let { kept -> FolderProblem.entries.firstOrNull { it.name == kept } }
        set(value) = disk.write(mapOf(KEY_PROBLEM to value?.name.orEmpty()))
}

internal fun folderCopyVault(context: Context): FolderCopyVault = FolderCopyVault(PreferencesDisk(context, STORE), KeystoreBox(KEY_ALIAS))

/** Encrypts a backup where it lies, when the driver chose encrypted copies. Never leaves it open then. */
@Throws(IOException::class)
internal fun FolderCopyVault.sealInPlace(file: File) {
    if (!sealing) return
    val key = key() ?: throw IOException("the key cannot be read")
    val sealed = File(file.path + ".sealed")
    try {
        sealBackup(file, sealed, key)
        if (!sealed.renameTo(file)) throw IOException("the sealed copy was not put in place")
    } finally {
        sealed.delete()
    }
}
