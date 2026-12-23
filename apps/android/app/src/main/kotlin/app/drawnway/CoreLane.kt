package app.drawnway

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * For the calls to the core that read answers of up to megabytes, which must not hold its
 * [thread]: the GPS fixes are taken there. The core reads with its state free and refuses what
 * was read for a route it no longer holds, so these calls may run beside the fixes. They run one
 * at a time, in the order asked.
 */
internal class CoreLane<C : Any>(
    private val thread: CoroutineDispatcher,
    compute: CoroutineDispatcher,
    /** Asked on the [thread] only. */
    private val core: () -> C?,
) {
    private val lane = compute.limitedParallelism(1)

    /** Null with no core. A caller cancelled meanwhile does not get the answer. */
    suspend fun <T> call(block: (C) -> T): T? {
        val held = withContext(thread) { core() } ?: return null
        return withContext(lane) { block(held) }
    }
}
