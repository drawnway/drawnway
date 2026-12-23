package app.drawnway.nav

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import okhttp3.Call
import okhttp3.Response
import java.io.IOException

/**
 * Makes the call on [io] and gives what [read] makes of the answer. A read from the network is
 * not stopped by an interrupt, so when nobody waits any more the call itself is cancelled:
 * without that it would hold its thread, and its turn, until it times out.
 */
internal suspend fun <T> Call.answered(
    io: CoroutineDispatcher,
    read: (Response) -> T,
): T =
    coroutineScope {
        val stopper =
            launch(io, CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    // Does nothing to a call that is over.
                    this@answered.cancel()
                }
            }
        try {
            runInterruptible(io) { execute().use(read) }
        } catch (e: IOException) {
            // A call stopped because nobody waits is not one that failed.
            ensureActive()
            throw e
        } finally {
            stopper.cancel()
        }
    }
