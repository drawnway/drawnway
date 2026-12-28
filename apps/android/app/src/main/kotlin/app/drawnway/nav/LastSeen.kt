package app.drawnway.nav

import app.drawnway.core.LocationFix
import app.drawnway.core.Point
import app.drawnway.core.isUsableAccuracy

/** A vehicle in a town is still on the same block. */
private const val RECENT_MS = 4_000uL

/** Where the vehicle was a moment ago, by the positions the trip gets anyway. */
internal class LastSeen(
    /** A position too vague to navigate by is no place to start a route from. */
    private val isUsable: (accuracyM: Double) -> Boolean = ::isUsableAccuracy,
    private val clock: () -> ULong,
) {
    private class Seen(
        val point: Point,
        val atMs: ULong,
    )

    /** Written by the thread of the receiver, read by the one of the screen. */
    @Volatile
    private var seen: Seen? = null

    fun saw(fix: LocationFix) {
        if (isUsable(fix.accuracyM)) seen = Seen(Point(fix.lat, fix.lng), clock())
    }

    /** Null when no position came for a while, as when no trip is under way. */
    fun point(): Point? = seen?.takeIf { clock() - it.atMs <= RECENT_MS }?.point
}
