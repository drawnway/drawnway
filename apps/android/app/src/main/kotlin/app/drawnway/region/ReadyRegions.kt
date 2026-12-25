package app.drawnway.region

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.util.Log
import app.drawnway.core.MapArea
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
    /** As published now. */
    val list: RegionList?,
    val regions: Map<String, ReadyRegion>,
    /** For each region, the list it was brought with. */
    private val covers: Map<String, RegionList>,
) {
    fun coversOf(id: String): RegionList? = covers[id] ?: list
}

/**
 * Answers from the regions kept on the device: which file calculates a route, the tiles of the
 * map, and the places to search. Read from any thread.
 */
internal class ReadyRegions(
    private val store: RegionStore,
) {
    @Volatile
    private var known = Known(null, emptyMap(), emptyMap())

    /** The files opened, by path. They stay open: a map asks for dozens of tiles at a time. */
    private val open = ConcurrentHashMap<String, SQLiteDatabase>()

    val isEmpty: Boolean
        get() = known.regions.isEmpty()

    /** Reads again what is kept. Not for the main thread. */
    @Synchronized
    fun reload() {
        val list = store.list()?.let(::read)
        val regions = store.ready().associateBy(ReadyRegion::id)
        val now = Known(list, regions, regions.mapNotNull { (id, region) -> coversOf(region)?.let { id to it } }.toMap())
        known = now
        val paths = now.regions.values.map { it.folder.path }
        for (path in open.keys.toList()) {
            if (paths.none { path.startsWith(it) }) open.remove(path)?.close()
        }
    }

    /** The file that can calculate what [request] asks, or null when no region kept holds all of it. */
    fun roadsFor(request: String): File? {
        val now = known
        return now.regions.values
            .firstOrNull { now.coversOf(it.id)?.answering(request, listOf(it.id)) != null }
            ?.file(RegionFileKind.ROADS)
    }

    /** Whether all of the map on screen is drawn from the device. */
    fun mapHolds(area: MapArea): Boolean {
        val now = known
        return now.regions.values.any { it.file(RegionFileKind.MAP) != null && now.coversOf(it.id)?.holdsView(it.id, area) == true }
    }

    /** The region a point is in, kept or not. */
    fun regionAt(point: Point): String? = known.list?.at(point)

    /** The lines around each region of the list, to draw them. Not for the main thread. */
    fun outlines(): Map<String, List<List<Point>>> =
        known.list?.let { list -> list.entries().associate { it.id to list.outline(it.id) } }.orEmpty()

    /** The search files, that of the region around [near] first. */
    fun places(near: Point?): List<SQLiteDatabase> {
        val now = known
        return now.regions.values
            .sortedByDescending { region -> near != null && now.coversOf(region.id)?.at(near) == region.id }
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
            val inside = now.coversOf(region.id)?.holdsTile(region.id, zoom.toUByte(), column.toUInt(), row.toUInt()) == true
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

    private fun coversOf(region: ReadyRegion): RegionList? =
        try {
            region.covers()?.let(::read)
        } catch (e: IOException) {
            Log.w(TAG, "What a region covers could not be read", e)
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
