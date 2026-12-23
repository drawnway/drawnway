package app.drawnway

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** When bytes last went to or came from another app, for a copy that may be long but not stand still. */
internal class Progress(
    private val nanos: () -> Long = System::nanoTime,
) {
    @Volatile
    private var last = nanos()

    fun made() {
        last = nanos()
    }

    fun idleMs(): Long = (nanos() - last) / NANOS_IN_MS
}

private const val NANOS_IN_MS = 1_000_000L

/**
 * Runs [call], which reaches into another app's provider. That app may fail in any way, or
 * never answer: both end as an IOException. The wait ends after [limitMs], counted from the last
 * [progress] when there is one, even when the thread is still stuck, and [call] is then no longer
 * active. Any exception of that app reaches this call, whatever its type.
 */
@Suppress("TooGenericExceptionCaught")
internal suspend fun <T> CoroutineScope.fromProvider(
    dispatcher: CoroutineDispatcher,
    limitMs: Long = PROVIDER_LIMIT_MS,
    progress: Progress? = null,
    call: CoroutineScope.() -> T,
): T {
    // Not a child of the caller, which would wait for a stuck thread.
    val asked =
        async(dispatcher) {
            try {
                Result.success(call())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    try {
        val answer = asked.answerWithin(limitMs, progress) ?: Result.failure(IOException("no answer in time"))
        return answer.getOrElse { throw IOException("the provider failed (${it.javaClass.simpleName})", it) }
    } finally {
        asked.cancel()
    }
}

private suspend fun <T : Any> Deferred<T>.answerWithin(
    limitMs: Long,
    progress: Progress?,
): T? {
    if (progress == null) return withTimeoutOrNull(limitMs) { await() }
    progress.made()
    var answer: T? = null
    var left = limitMs
    while (answer == null && left > 0) {
        answer = withTimeoutOrNull(left) { await() }
        left = limitMs - progress.idleMs()
    }
    return answer
}

/**
 * A stream another app serves. A failure of any kind is an IOException, and so is a read once
 * nobody waits for it, so that whoever reads it drops what was half read.
 */
internal class ProviderInput(
    source: InputStream,
    private val progress: Progress? = null,
    private val wanted: () -> Boolean,
) : FilterInputStream(source) {
    override fun read(): Int = guarded { super.read() }

    override fun read(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): Int = guarded { super.read(bytes, offset, length) }

    private inline fun guarded(read: () -> Int): Int {
        // Looked at first too: a read of a file that opened too late may block for ever.
        ensureWanted(wanted)
        val result = fromTheirs(read)
        progress?.made()
        ensureWanted(wanted)
        return result
    }
}

/**
 * The writing side of [ProviderInput]: no write starts once nobody waits for it, and a failure
 * of the other app is an IOException.
 */
internal class ProviderOutput(
    target: OutputStream,
    private val progress: Progress? = null,
    private val wanted: () -> Boolean,
) : FilterOutputStream(target) {
    override fun write(byte: Int) = guarded { out.write(byte) }

    override fun write(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ) = guarded { out.write(bytes, offset, length) }

    override fun flush() = fromTheirs { out.flush() }

    override fun close() = fromTheirs { out.close() }

    private inline fun guarded(write: () -> Unit) {
        ensureWanted(wanted)
        fromTheirs(write)
        progress?.made()
    }
}

private fun ensureWanted(wanted: () -> Boolean) {
    if (!wanted()) throw IOException("nobody waits for this file")
}

/** Runs [call] on a stream of another app, which may throw anything. */
@Suppress("TooGenericExceptionCaught")
private inline fun <T> fromTheirs(call: () -> T): T =
    try {
        call()
    } catch (e: RuntimeException) {
        throw IOException("the provider failed (${e.javaClass.simpleName})", e)
    }
