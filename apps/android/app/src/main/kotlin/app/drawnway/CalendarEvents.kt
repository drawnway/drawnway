package app.drawnway

import android.content.ContentResolver
import android.content.ContentUris
import android.provider.CalendarContract.Instances
import android.util.Log

private const val TAG = "CalendarEvents"
private const val LOOK_AHEAD_MS = 14L * 24 * 60 * 60 * 1000
private const val MAX_EVENTS = 20
private const val MAX_ROWS = 500
private const val MAX_TEXT = 120

/** The columns of the query, in the order it names them. */
private const val TITLE_COLUMN = 0
private const val LOCATION_COLUMN = 1
private const val BEGIN_COLUMN = 2
private const val ALL_DAY_COLUMN = 3

/** An event of the calendar that says where it is. */
data class CalendarEvent(
    val title: String,
    val location: String,
    val beginMillis: Long,
)

/** A row of the calendar, as far as it is looked at. */
internal data class EventRow(
    val title: String?,
    val location: String?,
    val beginMillis: Long,
    val allDay: Boolean,
)

/**
 * The events a drive can be planned to: still to come, at an hour of a day, at a place that is
 * not a link to a meeting on line. The next one first.
 */
internal fun drivableEvents(
    rows: List<EventRow>,
    nowMillis: Long,
): List<CalendarEvent> =
    rows
        .asSequence()
        .filter { !it.allDay && it.beginMillis > nowMillis }
        .mapNotNull { row ->
            val location = row.location?.trim().orEmpty()
            if (location.isEmpty() || "://" in location) return@mapNotNull null
            CalendarEvent(
                row.title
                    ?.trim()
                    .orEmpty()
                    .take(MAX_TEXT),
                location.take(MAX_TEXT),
                row.beginMillis,
            )
        }.sortedBy { it.beginMillis }
        .take(MAX_EVENTS)
        .toList()

/** Reads the calendars of this device. Empty without the permission. Not for the main thread. */
internal fun readEvents(
    resolver: ContentResolver,
    nowMillis: Long,
): List<CalendarEvent> {
    val uri = Instances.CONTENT_URI.buildUpon()
    ContentUris.appendId(uri, nowMillis)
    ContentUris.appendId(uri, nowMillis + LOOK_AHEAD_MS)
    val columns = arrayOf(Instances.TITLE, Instances.EVENT_LOCATION, Instances.BEGIN, Instances.ALL_DAY)
    val rows: List<EventRow>? =
        try {
            resolver.query(uri.build(), columns, null, null, "${Instances.BEGIN} ASC")?.use { cursor ->
                buildList {
                    while (size < MAX_ROWS && cursor.moveToNext()) {
                        val title = cursor.getString(TITLE_COLUMN)
                        val location = cursor.getString(LOCATION_COLUMN)
                        add(EventRow(title, location, cursor.getLong(BEGIN_COLUMN), cursor.getInt(ALL_DAY_COLUMN) != 0))
                    }
                }
            }
        } catch (e: SecurityException) {
            Log.i(TAG, "The calendar is not allowed (${e.javaClass.simpleName})")
            null
        }
    return drivableEvents(rows.orEmpty(), nowMillis)
}
