package app.drawnway

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException

/** What the screen shows while a sealed backup is being opened. */
enum class UnlockAsk {
    /** The recovery code is needed. */
    Code,

    /** What was typed is no whole code. */
    Mistyped,

    /** A whole code, of other copies. */
    OtherCode,

    /** The code is right and the file is not whole. */
    Damaged,
}

/** The driver put the question of the code away. Nothing failed, and nothing was restored. */
internal class RestorePutAway : IOException("no recovery code")

/** Opens a backup to be restored, plain or sealed, with the key kept here or the code the driver types. */
internal class BackupUnlock(
    /** The key this phone seals its own copies with, if any. */
    private val kept: () -> ByteArray?,
) {
    private val asking = MutableStateFlow<UnlockAsk?>(null)
    val ask: StateFlow<UnlockAsk?> = asking.asStateFlow()

    private class Request(
        val file: File,
        val key: CompletableDeferred<ByteArray?> = CompletableDeferred(),
    )

    @Volatile
    private var request: Request? = null
    private val oneAtATime = Mutex()

    /** Hands [use] the plain backup [file] holds. Call off the main thread. */
    suspend fun <T> opened(
        file: File,
        use: suspend (File) -> T,
    ): T {
        if (!isSealed(file)) return use(file)
        val plain = File.createTempFile("unsealed", ".zip", file.parentFile)
        try {
            unseal(file, plain)
            return use(plain)
        } finally {
            plain.delete()
        }
    }

    /** The code the driver typed. */
    fun answer(typed: String) {
        val waiting = request ?: return
        val key = keyOfRecoveryCode(typed)
        when {
            key == null -> asking.value = UnlockAsk.Mistyped
            !opensWith(waiting.file, key) -> asking.value = UnlockAsk.OtherCode
            else -> waiting.key.complete(key)
        }
    }

    /** Puts the question away. A restore still waiting for the code is given up. */
    fun dismiss() {
        request?.key?.complete(null)
        asking.value = null
    }

    private suspend fun unseal(
        sealed: File,
        plain: File,
    ) {
        val key = kept()?.takeIf { opensWith(sealed, it) } ?: typed(sealed)
        try {
            openSealed(sealed, plain, key)
        } catch (e: IOException) {
            asking.value = UnlockAsk.Damaged
            throw e
        }
    }

    private suspend fun typed(sealed: File): ByteArray =
        oneAtATime.withLock {
            val waiting = Request(sealed)
            request = waiting
            asking.value = UnlockAsk.Code
            try {
                waiting.key.await().also { asking.value = null } ?: throw RestorePutAway()
            } finally {
                request = null
                if (!waiting.key.isCompleted) asking.value = null
            }
        }
}
