package app.drawnway

import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

private const val TAG = "PlateRules"

/** The published rules change with holidays and suspensions: a file is asked for again after this. */
private const val RULES_FRESH_MS = 7L * 24 * 60 * 60 * 1000

private const val RULES_FILE = "rules.json"

/** What the core says of a rules file it can read. */
internal class RulesAge(
    /** When the first rule of the file stops being vouched for. Null for a file with no zones. */
    val expiresAtMs: Long?,
)

private class KeptRules(
    val bytes: ByteArray,
    val savedAtMs: Long,
)

/**
 * The file of plate restriction rules kept on the device. It is downloaded only when it is asked
 * for and the kept one is missing or old, and at most once each time the app starts.
 */
internal class PlateRules(
    private val folder: File,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    /** The published file. Null when it could not be had. */
    private val fetch: suspend () -> ByteArray?,
    /** Null for bytes the core cannot read as rules. */
    private val ageOf: suspend (ByteArray) -> RulesAge?,
    private val wallClock: () -> Long,
) {
    /** The one download of this run. A caller that gives up waiting does not stop it. */
    private var download: Deferred<ByteArray?>? = null

    /** The newest rules to be had, or null when there are none. Not for two threads at once. */
    suspend fun current(): ByteArray? {
        val kept = withContext(io) { read() }
        if (kept != null && !isDue(kept)) return kept.bytes
        val asked = download ?: scope.async { renew() }.also { download = it }
        return asked.await() ?: kept?.bytes
    }

    private suspend fun isDue(kept: KeptRules): Boolean {
        val now = wallClock()
        val age = ageOf(kept.bytes)
        return age == null || now - kept.savedAtMs >= RULES_FRESH_MS || (age.expiresAtMs ?: Long.MAX_VALUE) <= now
    }

    /** An answer that is not a rules file is dropped, so the one kept before stays. */
    private suspend fun renew(): ByteArray? {
        val fresh = fetch()?.takeIf { ageOf(it) != null } ?: return null
        withContext(io) { write(fresh) }
        return fresh
    }

    private fun read(): KeptRules? =
        try {
            File(folder, RULES_FILE).takeIf(File::isFile)?.let { KeptRules(it.readBytes(), it.lastModified()) }
        } catch (e: IOException) {
            Log.w(TAG, "The kept rules cannot be read", e)
            null
        }

    /** Written beside and moved over, so an app closed halfway leaves the old file whole. */
    private fun write(bytes: ByteArray) {
        try {
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("no folder for the rules")
            val next = File(folder, "$RULES_FILE.tmp")
            next.writeBytes(bytes)
            next.setLastModified(wallClock())
            if (!next.renameTo(File(folder, RULES_FILE))) throw IOException("the rules file cannot be replaced")
        } catch (e: IOException) {
            Log.w(TAG, "The rules cannot be kept", e)
        }
    }
}
