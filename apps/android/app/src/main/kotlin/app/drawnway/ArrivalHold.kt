package app.drawnway

import app.drawnway.core.DriveState
import kotlin.math.floor
import kotlin.math.max

/**
 * Holds the arrival minute still. The time left is counted from the last position and the screen
 * adds it to the clock a moment later, so an arrival close to the turn of a minute would be
 * written as one minute and the other in turns.
 */
internal class ArrivalHold(
    private val now: () -> Long,
) {
    private var minute: Long? = null

    /** The same view, its time left nudged so that the arrival stays in the minute held. */
    fun steady(drive: DriveState?): DriveState? {
        val left = drive?.timeLeftS?.takeIf { it.isFinite() }
        if (left == null) {
            minute = null
            return drive
        }
        val held = heldArrival(minute, now() / MILLIS_PER_SECOND, max(left, 0.0))
        minute = held.minute
        return drive.copy(timeLeftS = held.secondsLeft)
    }
}

/** The arrival minute, counted from 1970, and the time left that reads as that minute. */
internal data class HeldArrival(
    val minute: Long,
    val secondsLeft: Double,
)

/**
 * Keeps [minute] while the arrival stays within [SLACK_S] of it, so that it takes a real change
 * to move it and none flips it back and forth.
 */
internal fun heldArrival(
    minute: Long?,
    nowSeconds: Double,
    secondsLeft: Double,
): HeldArrival {
    val arrival = nowSeconds + secondsLeft
    val kept = minute?.takeIf { arrival >= it * MINUTE_S - SLACK_S && arrival < (it + 1) * MINUTE_S + SLACK_S }
    val shown = kept ?: floor(arrival / MINUTE_S).toLong()
    // Away from both ends of the minute: the screen reads the clock after this does.
    val inside = arrival.coerceIn(shown * MINUTE_S + MARGIN_S, (shown + 1) * MINUTE_S - MARGIN_S)
    return HeldArrival(shown, max(inside - nowSeconds, 0.0))
}

private const val MILLIS_PER_SECOND = 1_000.0
private const val MINUTE_S = 60.0
private const val SLACK_S = 20.0
private const val MARGIN_S = 5.0
