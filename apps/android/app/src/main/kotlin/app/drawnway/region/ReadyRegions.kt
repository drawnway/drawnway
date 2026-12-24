package app.drawnway.region

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.util.Log
import app.drawnway.core.Point
import app.drawnway.core.RegionFileKind
import app.drawnway.core.RegionList
import app.drawnway.core.RegionListException
import app.drawnway.direct
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream

private const val TAG = "ReadyRegions"

/** What of the kept regions serves the app now. Replaced as a whole when it changes. */
private class Known(
    val list: RegionList?,
    val regions: Map<String, ReadyRegion>,
)

/**
 * Answers from the regions kept on the device: which file calculates a route, the tiles of the
 * map, and the places to search. Read from any thread.
 */
internal class ReadyRegions(
    private val store: RegionStore,
) {
    @Volatile
    private var known = Known(null, emptyMap())

    /** The files opened, by path. They stay open: a map asks for dozens of tiles at a time. */
    private val open = ConcurrentHashMap<String, SQLiteDatabase>()

    val isEmpty: Boolean
        get() = known.regions.isEmpty()

    /** Reads again what is kept. Not for the main thread. */
    @Synchronized
    fun reload() {
        val list = store.list()?.let(::read)
        val now = Known(list, store.ready().associateBy(ReadyRegion::id))
        known = now
        val paths = now.regions.values.map { it.folder.path }
        for (path in open.keys.toList()) {
            if (paths.none { path.startsWith(it) }) open.remove(path)?.close()
        }
    }

    /** The file that can calculate what [request] asks, or null when no region kept holds all of it. */
    fun roadsFor(request: String): File? {
        val now = known
        if (now.regions.isEmpty()) return null
        return now.list
            ?.answering(request, now.regions.keys.toList())
            ?.let(now.regions::get)
            ?.file(RegionFileKind.ROADS)
    }

    /** The region a point is in, kept or not. */
    fun regionAt(point: Point): String? = known.list?.at(point)

    /** The search files, that of the region around [near] first. */
    fun places(near: Point?): List<SQLiteDatabase> {
        val now = known
        val here = near?.let { now.list?.at(it) }
        return now.regions.values
            .sortedByDescending { it.id == here }
            .mapNotNull { it.file(RegionFileKind.PLACES)?.let(::opened) }
    }

    /**
     * One tile of the map, unpacked. With [whole] only a tile that lies all inside its region is
     * given, as one over the edge has a part missing. An empty answer is a tile with nothing on it.
     */
    fun tile(
        zoom: Int,
        column: Int,
        row: Int,
        whole: Boolean,
    ): ByteArray? {
        val now = known
        for (region in now.regions.values) {
            val inside = now.list?.holdsTile(region.id, zoom.toUByte(), column.toUInt(), row.toUInt()) == true
            val file = region.takeIf { inside || !whole }?.file(RegionFileKind.MAP) ?: continue
            val bytes = opened(file)?.let { read(it, zoom, column, row) }
            // One the file has not is empty only where the region has everything.
            if (bytes != null && (bytes.isNotEmpty() || inside)) return bytes
        }
        return null
    }

    /** Empty when the file has no such tile, null when it could not be read. */
    private fun read(
        map: SQLiteDatabase,
        zoom: Int,
        column: Int,
        row: Int,
    ): ByteArray? =
        try {
            // The file counts its rows from the south.
            val fromSouth = (1 shl zoom) - 1 - row
            map
                .rawQuery(TILE, arrayOf(zoom.toString(), column.toString(), fromSouth.toString()))
                .use { if (it.moveToFirst()) it.getBlob(0) else null }
                ?.let { packed -> GZIPInputStream(ByteArrayInputStream(packed)).use { it.readBytes() } }
                ?: ByteArray(0)
        } catch (e: SQLiteException) {
            Log.w(TAG, "A tile could not be read", e)
            null
        } catch (e: IOException) {
            Log.w(TAG, "A tile could not be unpacked", e)
            null
        } catch (e: IllegalStateException) {
            // The region was deleted or replaced while this was asked.
            Log.w(TAG, "The map was closed", e)
            null
        }

    private fun opened(file: File): SQLiteDatabase? =
        try {
            open.computeIfAbsent(file.path) { path ->
                SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS)
            }
        } catch (e: SQLiteException) {
            Log.w(TAG, "A file of a region could not be opened", e)
            null
        }

    private fun read(bytes: ByteArray): RegionList? =
        try {
            RegionList.read(bytes.direct())
        } catch (e: RegionListException) {
            Log.w(TAG, "The list of regions could not be read", e)
            null
        }
}

private const val TILE = "SELECT tile_data FROM tiles WHERE zoom_level = ? AND tile_column = ? AND tile_row = ?"
