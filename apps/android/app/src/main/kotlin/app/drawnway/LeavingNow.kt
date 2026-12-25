package app.drawnway

import app.drawnway.core.requestLeavingAt
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private val MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm", Locale.ROOT)
private const val DAY_SIGN = "@"

/** [request] for a car that leaves now, so that a street closed at this hour is gone around. */
internal fun leavingNow(request: String): String = requestLeavingAt(request, LocalDateTime.now().format(MINUTE))

/** The mark of a corrected line that is good for [day] only, since what it goes around is open on others. */
internal fun String.onlyOn(day: String): String = "$this $DAY_SIGN$day".trim()

/** Whether a corrected line with this mark is good on [day]. */
internal fun String.isGoodOn(day: String): Boolean = split(' ').filter { it.startsWith(DAY_SIGN) }.all { it == DAY_SIGN + day }
