package app.drawnway

import app.drawnway.core.CoreException
import app.drawnway.core.Point
import app.drawnway.core.RefusedEntry
import app.drawnway.core.routeInfo
import java.time.LocalDate

/**
 * Whether a corrected line kept beside its route is still the one to drive: made for the list of
 * today, as asked when the route is opened. One that is not must not be sent or cut in its place.
 */
internal class CorrectionFits(
    private val refused: () -> List<RefusedEntry>,
    private val today: () -> String = { LocalDate.now().toString() },
    private val lineOf: (ByteArray) -> List<Point> = { routeInfo(it.direct()).geometry },
) {
    operator fun invoke(
        mark: String?,
        corrected: ByteArray,
    ): Boolean {
        // One that says nothing of its list is taken to be for this one.
        if (mark == null) return true
        val now = refused()
        return mark.isGoodOn(today()) && isListOf(mark, now, if (now.isEmpty()) emptyList() else lineOrNone(corrected) ?: return false)
    }

    private fun lineOrNone(corrected: ByteArray): List<Point>? =
        try {
            lineOf(corrected)
        } catch (_: CoreException) {
            null
        }
}
