package app.drawnway

import android.util.Log
import app.drawnway.core.CoreException
import app.drawnway.core.readPlannedRoute
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

private const val TAG = "DrawingDrafts"
private const val FIELD = '\t'
private const val LINE_END = '\n'.code.toByte()

/** A drawing kept while it is made, and the saved route it changes. */
internal class Draft(
    val drawing: Drawing,
    val from: String?,
)

/**
 * The one drawing under way, kept in the app's private storage in case the system closes the
 * app: a first line with what the route file has no place for, and then the route file.
 */
internal class DrawingDrafts(
    private val file: File,
    private val dispatchers: DriveDispatchers,
    /** Writes the route file of a drawing. Null when it cannot be one. */
    private val encode: suspend (Drawing) -> ByteArray? = { writePlan(it.trace.toPlan(it.name), null, dispatchers.compute) },
    private val decode: suspend (ByteArray) -> Drawing? = { bytes ->
        withContext(dispatchers.compute) {
            try {
                readPlannedRoute(bytes.direct())?.toDrawing()
            } catch (e: CoreException) {
                Log.w(TAG, "A drawing could not be read again (${e.javaClass.simpleName})")
                null
            }
        }
    },
) {
    private val files = dispatchers.io.limitedParallelism(1)

    /** Keeps [drawing] in the place of the one before. One of less than two points is not worth keeping. */
    suspend fun write(
        drawing: Drawing,
        from: String?,
    ) {
        if (drawing.trace.points.size < 2) return
        val route = encode(drawing) ?: return
        withContext(files) {
            try {
                file.writeAtomically(headOf(drawing, from).toByteArray() + LINE_END + route)
            } catch (e: IOException) {
                Log.w(TAG, "A drawing could not be kept (${e.javaClass.simpleName})")
            }
        }
    }

    suspend fun read(): Draft? {
        val bytes =
            withContext(files) {
                try {
                    file.takeIf(File::isFile)?.readBytes()
                } catch (e: IOException) {
                    Log.w(TAG, "A drawing could not be read again (${e.javaClass.simpleName})")
                    null
                }
            } ?: return null
        val end = bytes.indexOf(LINE_END)
        if (end < 0) return null
        val drawn = decode(bytes.copyOfRange(end + 1, bytes.size)) ?: return null
        return draftOf(bytes.decodeToString(0, end), drawn)
    }

    suspend fun clear() {
        withContext(files) { file.delete() }
    }
}

/** The route changed, whether a part was not seen, the legs still to find a road for, and the name. */
internal fun headOf(
    drawing: Drawing,
    from: String?,
): String {
    val waiting =
        drawing.trace.legs.indices
            .filter { drawing.trace.legs[it] is DrawnLeg.Waiting }
    val name = drawing.name.filterNot { it.isISOControl() }
    return listOf(from.orEmpty(), drawing.incomplete, waiting.joinToString(","), name).joinToString(FIELD.toString())
}

/** What [headOf] wrote, put back on the drawing read from the route file. */
internal fun draftOf(
    head: String,
    drawn: Drawing,
): Draft? {
    val fields = head.split(FIELD)
    if (fields.size != HEAD_FIELDS) return null
    val (from, incomplete, waiting, name) = fields
    val unsolved = waiting.split(',').mapNotNull(String::toIntOrNull).toSet()
    val legs = drawn.trace.legs.mapIndexed { index, leg -> if (index in unsolved) DrawnLeg.Waiting(leg.id) else leg }
    val drawing = drawn.copy(trace = drawn.trace.copy(legs = legs), name = name, incomplete = incomplete == "true")
    return Draft(drawing, from.ifEmpty { null })
}

private const val HEAD_FIELDS = 4

/** Folders with what was asked of the network along a route, kept by the id of the route. */
private val ASKED_FOR = listOf("roadside", "road-rules", "limits", "nearby")

/** Removes what was asked for along the line the route [id] had before. Reads the disk. */
internal fun forgetAskedFor(
    files: File,
    id: String,
) {
    for (folder in ASKED_FOR) {
        File(files, folder).listFiles { file -> file.isFile && file.name.startsWith(id) }?.forEach { it.delete() }
    }
}
