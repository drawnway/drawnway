package app.drawnway

import android.util.Log
import app.drawnway.core.RoadTile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

private const val TAG = "TileFiles"
private const val DAY_MS = 24L * 60 * 60 * 1000

/** The files are written again every week. */
private const val FRESH_MS = 7 * DAY_MS

/** A file that nothing brought again in this long is dropped. */
private const val KEPT_MS = 180 * DAY_MS

/** After a file could not be had the network is left alone for this long. */
internal const val TILE_WAIT_MS = 60_000L

/** As the list writes a tile: `47/72`. */
private val TILE_NAME = Regex("""\d{1,3}/\d{1,3}""")

/** Enough of a file to tell a web page by. */
private const val PAGE_START = 64

/** The tiles that have a file at all. In every other there is nothing to tell. */
private const val LIST = "tiles.txt"

/** The files for a few tiles, all there are, and whether each was as new as it gets. */
internal class FoundTiles(
    val files: List<ByteArray>,
    val fresh: Boolean,
)

/**
 * What is published for the app in one file for each part of the map that has any. The files stay on
 * the device, so what they tell is known with no network too, and which road is asked about is told
 * to nobody.
 */
internal class TileFiles(
    private val folder: File,
    private val io: CoroutineDispatcher,
    /** A published file, by its name under the folder of its kind. */
    private val fetch: suspend (String) -> ByteArray?,
    /** Whether the driver lets the app ask for what is not on the device. */
    private val mayAsk: () -> Boolean,
    private val wallClock: () -> Long,
    /** How the list writes a tile. Several files may be of one, each with who tells of it before the numbers. */
    private val tileName: Regex = TILE_NAME,
    private val notKept: (IOException) -> Unit = { Log.w(TAG, "What was published cannot be kept", it) },
) {
    private val gate = Mutex()
    private var missedAt: Long? = null

    /**
     * What is known of [tiles], or null when that of one of them is not.
     * With [ask] what is missing or a week old is brought first.
     */
    suspend fun of(
        tiles: List<RoadTile>,
        ask: Boolean,
    ): FoundTiles? {
        // What is on the device waits for no download of another part of the map.
        val here = read(tiles, ask = false)
        return if (!ask || here?.fresh == true) here else gate.withLock { read(tiles, ask = true) }
    }

    /** Files that cannot be read are brought anew. */
    suspend fun forget(tiles: List<RoadTile>) {
        gate.withLock {
            withContext(io) {
                val ends = tiles.map { "-${it.x}-${it.y}.json" }
                folder.listFiles()?.filter { file -> ends.any { "-${file.name}".endsWith(it) } }?.forEach(File::delete)
            }
        }
    }

    private suspend fun read(
        tiles: List<RoadTile>,
        ask: Boolean,
    ): FoundTiles? {
        val list = kept(LIST, LIST, ask) ?: return null
        val listed = list.first.tileNames()
        val files =
            tiles.flatMap { tile -> listed.filter { "/$it".endsWith("/${tile.x}/${tile.y}") } }.map { name ->
                kept("${name.replace('/', '-')}.json", "$name.json", ask) ?: return null
            }
        return FoundTiles(files.map { it.first }, list.second && files.all { it.second })
    }

    /** The file and whether it is new, or null when it cannot be had. */
    private suspend fun kept(
        name: String,
        path: String,
        ask: Boolean,
    ): Pair<ByteArray, Boolean>? {
        val file = File(folder, name)
        // The time first: a file replaced in between is then taken for older than it is, never for newer.
        val writtenAt = file.lastModified()
        val old = withContext(io) { read(file) }
        if (old != null && wallClock() - writtenAt < FRESH_MS) return old to true
        val waits = missedAt?.let { wallClock() - it < TILE_WAIT_MS } == true
        val asks = ask && !waits && mayAsk()
        val fresh =
            if (asks) {
                fetch(path)?.takeIf { it.isPublished(name) }.also { missedAt = if (it == null) wallClock() else null }
            } else {
                null
            }
        if (fresh == null) return old?.let { it to false }
        val written =
            withContext(io) {
                if (name == LIST) folder.listFiles()?.filter { wallClock() - it.lastModified() > KEPT_MS }?.forEach(File::delete)
                write(file, fresh)
            }
        // Of use now. What is not on the device has to be brought again.
        return fresh to written
    }

    private fun read(file: File): ByteArray? =
        try {
            file.takeIf(File::isFile)?.readBytes()
        } catch (e: IOException) {
            Log.w(TAG, "What was kept of a part of the map cannot be read", e)
            null
        }

    /** Whether the file is in its place. */
    private fun write(
        file: File,
        bytes: ByteArray,
    ): Boolean {
        val part = File(folder, "${file.name}.part")
        return try {
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("no folder for the parts of the map")
            part.writeBytes(bytes)
            // Put in place whole: half a file tells nothing.
            if (!part.renameTo(file)) throw IOException("the file cannot take its place")
            true
        } catch (e: IOException) {
            notKept(e)
            false
        }
    }

    private fun ByteArray.tileNames(): Set<String> =
        decodeToString().lineSequence().map(String::trim).filterTo(LinkedHashSet(), String::isNotEmpty)

    /** Whether it is what is published, and not the page of a network that wants a login, which would tell of nothing there. */
    private fun ByteArray.isPublished(name: String): Boolean =
        if (name == LIST) {
            tileNames().let { names -> names.isNotEmpty() && names.all(tileName::matches) }
        } else {
            isNotEmpty() && !decodeToString(endIndex = minOf(size, PAGE_START)).trimStart().startsWith('<')
        }
}
