package app.drawnway

import android.util.Log
import app.drawnway.core.OwnAlert
import app.drawnway.core.OwnAlertKind
import java.io.File
import java.io.IOException

/** The most marks kept, the same as the core holds. */
internal const val MAX_OWN_ALERTS = 2_000

private const val TAG = "OwnAlerts"
private const val FIELDS = 5
private const val NEW_SUFFIX = ".new"
private const val COURSE_FIELD = 4
private const val MAX_LAT = 90.0
private const val MAX_LNG = 180.0
private const val TURN_DEG = 360.0

/** The street and the day of a mark stand on a line of their own, which starts with this. */
private const val MORE = "more"
private const val MORE_FIELDS = 4
private const val MORE_ID = 1
private const val MORE_DAY = 2
private const val MORE_STREET = 3

/** With this the most marks, written as GPX, are still a file its reader takes. */
private const val MAX_STREET = 60

/** Days since 1970-01-01, to past the year 2200. A date is not made of any number. */
private val DAYS = 0L..100_000L

/** The name a kind has in the files, which a change of the enum must not change. */
internal val OwnAlertKind.fileName: String
    get() =
        when (this) {
            OwnAlertKind.HOLE -> "hole"
            OwnAlertKind.BUMP -> "bump"
            OwnAlertKind.CAMERA -> "camera"
        }

internal fun ownAlertKind(name: String): OwnAlertKind? = OwnAlertKind.entries.firstOrNull { it.fileName == name }

/** A mark, or null for one at no place on Earth or with no course. */
internal fun ownAlertOf(
    id: ULong,
    kind: OwnAlertKind,
    lat: Double?,
    lng: Double?,
    course: Double?,
): OwnAlert? {
    val placed = lat != null && lng != null && lat in -MAX_LAT..MAX_LAT && lng in -MAX_LNG..MAX_LNG
    return if (placed && course != null && course in 0.0..TURN_DEG) OwnAlert(id, kind, lat, lng, course) else null
}

/** A street's name from outside: one line, nothing unseen, bounded. */
internal fun cleanStreet(name: String): String? =
    wholeText(name.filterNot { it.isISOControl() || it.category == CharCategory.FORMAT || it >= '\uFFFE' }.trim(), MAX_STREET)
        .trim()
        .ifEmpty { null }

/** The mark with what the list says of it. Neither is part of what makes it this mark. */
internal fun OwnAlert.labelled(
    street: String?,
    madeDay: Long?,
): OwnAlert = copy(street = street?.let(::cleanStreet), madeDay = madeDay?.takeIf { it in DAYS })

/** The driver's marks in one small file in the app's private storage. They are sent nowhere. */
internal class OwnAlertStore(
    private val file: File,
) {
    /**
     * The marks kept, the damaged lines left out. Null for a file that is there and cannot be read:
     * it must not be written over.
     */
    fun load(): List<OwnAlert>? =
        try {
            // Each mark has a line, and may have a second.
            if (file.exists()) file.useLines { marksOf(it.take(2 * MAX_OWN_ALERTS)) } else emptyList()
        } catch (e: IOException) {
            Log.w(TAG, "The marked alerts could not be read (${e.javaClass.simpleName})")
            null
        }

    /** Written beside the file and moved over it, so a crash half way leaves the old one. */
    @Throws(IOException::class)
    fun save(alerts: List<OwnAlert>) {
        val next = File(file.parentFile, file.name + NEW_SUFFIX)
        val marks = alerts.map { listOf(it.id, it.kind.fileName, it.lat, it.lng, it.courseDeg) }
        // After all the marks: a version from before these lines reads the first ones and passes over these.
        val more =
            alerts
                .filter { it.street != null || it.madeDay != null }
                .map { listOf(MORE, it.id, it.madeDay?.toString().orEmpty(), it.street.orEmpty()) }
        try {
            next.writeText((marks + more).joinToString("") { it.joinToString("\t", postfix = "\n") })
            if (!next.renameTo(file)) throw IOException("could not replace the marked alerts")
        } finally {
            // Gone after the move. After a failure it would keep marks the driver may delete.
            if (next.exists() && !next.delete()) Log.w(TAG, "A copy of the marked alerts was left behind")
        }
    }
}

private fun marksOf(lines: Sequence<String>): List<OwnAlert> {
    val (more, marks) = lines.map { it.split('\t') }.toList().partition { it.size == MORE_FIELDS && it.first() == MORE }
    val said = more.associateBy { it[MORE_ID].toULongOrNull() }
    return marks.mapNotNull(::alertOf).take(MAX_OWN_ALERTS).map { mark ->
        said[mark.id]?.let { mark.labelled(it[MORE_STREET], it[MORE_DAY].toLongOrNull()) } ?: mark
    }
}

private fun alertOf(fields: List<String>): OwnAlert? {
    if (fields.size != FIELDS) return null
    val (first, named, lat, lng) = fields
    val id = first.toULongOrNull()
    val kind = ownAlertKind(named)
    return if (id == null ||
        kind == null
    ) {
        null
    } else {
        ownAlertOf(id, kind, lat.toDoubleOrNull(), lng.toDoubleOrNull(), fields[COURSE_FIELD].toDoubleOrNull())
    }
}
