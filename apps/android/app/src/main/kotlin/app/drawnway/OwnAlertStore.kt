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
            if (file.exists()) file.useLines { lines -> lines.take(MAX_OWN_ALERTS).mapNotNull(::alertOf).toList() } else emptyList()
        } catch (e: IOException) {
            Log.w(TAG, "The marked alerts could not be read (${e.javaClass.simpleName})")
            null
        }

    /** Written beside the file and moved over it, so a crash half way leaves the old one. */
    @Throws(IOException::class)
    fun save(alerts: List<OwnAlert>) {
        val next = File(file.parentFile, file.name + NEW_SUFFIX)
        try {
            next
                .writeText(
                    alerts.joinToString("") {
                        listOf(it.id, it.kind.fileName, it.lat, it.lng, it.courseDeg).joinToString("\t", postfix = "\n")
                    },
                )
            if (!next.renameTo(file)) throw IOException("could not replace the marked alerts")
        } finally {
            // Gone after the move. After a failure it would keep marks the driver may delete.
            if (next.exists() && !next.delete()) Log.w(TAG, "A copy of the marked alerts was left behind")
        }
    }
}

private fun alertOf(line: String): OwnAlert? {
    val fields = line.split('\t').takeIf { it.size == FIELDS } ?: return null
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
