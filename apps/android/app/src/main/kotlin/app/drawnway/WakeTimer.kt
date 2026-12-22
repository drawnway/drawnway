package app.drawnway

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The one moment the core asked to be woken at. Arming it again replaces the moment before,
 * and arming it with nothing leaves no wake pending.
 */
internal class WakeTimer(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher,
    private val clock: () -> ULong,
    private val onWake: () -> Unit,
) {
    private var waiting: Job? = null

    /** Called from the core's thread and the main one, so one call at a time. */
    @Synchronized
    fun arm(atMs: ULong?) {
        waiting?.cancel()
        waiting =
            atMs?.let { at ->
                scope.launch(dispatcher) {
                    delay((at.toLong() - clock().toLong()).coerceAtLeast(0))
                    onWake()
                }
            }
    }
}
