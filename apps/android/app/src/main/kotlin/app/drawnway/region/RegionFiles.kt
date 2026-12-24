package app.drawnway.region

import android.content.Context
import android.util.Log
import app.drawnway.BuildConfig
import app.drawnway.core.RegionEntry
import app.drawnway.core.RegionList
import app.drawnway.core.RegionListException
import app.drawnway.direct
import app.drawnway.nav.answered
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

private const val TAG = "RegionFiles"
private const val SILENT_S = 30L
private const val MOST_BYTES = 4L * 1024 * 1024
private const val FONT = "Noto Sans Regular"

/** A region to download, and the list it was read from. */
internal class WantedRegion(
    val entry: RegionEntry,
    val list: ByteArray,
)

/** The kept regions and the ways to bring them, shared by the app and the work the system runs for it. */
internal class RegionFiles private constructor(
    context: Context,
) {
    private val root = File(context.noBackupFilesDir, "regions")
    private val io = Dispatchers.IO
    private val agent = "Drawnway/${BuildConfig.VERSION_NAME} (${BuildConfig.APPLICATION_ID})"

    /** No limit on the whole call, as a file takes minutes. A server that falls silent is given up. */
    private val client =
        OkHttpClient
            .Builder()
            .readTimeout(SILENT_S, TimeUnit.SECONDS)
            .build()

    val store = RegionStore(root)
    val ready = ReadyRegions(store)
    val fetch = RegionFetch(client, BuildConfig.REGION_FILES_URL, agent, store, io)
    val basics = MapBasics(File(root, ".map"), BuildConfig.MAP_TILES_URL, BuildConfig.MAP_LETTERS_URL, FONT)

    private val writers = ConcurrentHashMap<String, Mutex>()

    /** Held by whoever writes or deletes the files of a region. */
    fun writer(id: String): Mutex = writers.computeIfAbsent(id) { Mutex() }

    /** The published regions, as the kept list has them. Not for the main thread. */
    fun entries(): List<RegionEntry> =
        store
            .list()
            ?.let(::read)
            ?.entries()
            .orEmpty()

    /** A region to download, or null when the kept list does not have it. Not for the main thread. */
    fun wanted(
        id: String?,
        withMap: Boolean,
    ): WantedRegion? {
        val list = store.list() ?: return null
        return read(list)?.entries()?.find { it.id == id }?.let { WantedRegion(it.wanted(withMap), list) }
    }

    /** Downloads the list again. Returns whether a list the app can read arrived. */
    suspend fun renewList(): Boolean =
        withContext(io) {
            val bytes = small(BuildConfig.REGION_LIST_URL)
            val published = bytes?.let(::read)?.entries().orEmpty()
            // A list with nothing the app can use would hide what is kept.
            if (bytes == null || published.isEmpty() || !store.keepList(bytes)) return@withContext false
            for (entry in published) {
                val writer = writer(entry.id)
                // One on its way is left alone: it drops the older ones itself when it is whole.
                if (!writer.tryLock()) continue
                try {
                    store.dropBegunBefore(entry)
                } finally {
                    writer.unlock()
                }
            }
            true
        }

    /** Brings what the map needs beside its tiles. False when a part of it is not here: the map would not draw. */
    suspend fun fetchBasics(): Boolean {
        // The letters never change. Where the tiles are does, with each new map.
        for (url in basics.urls.filterNot { basics.isLetters(it) && basics.kept(it) != null }) {
            small(url)?.let { keep(url, it) }
        }
        return basics.urls.all { basics.kept(it) != null }
    }

    private fun keep(
        url: String,
        bytes: ByteArray,
    ) {
        try {
            basics.keep(url, bytes)
        } catch (e: IOException) {
            Log.w(TAG, "A file of the map was not kept", e)
        }
    }

    private suspend fun small(url: String): ByteArray? =
        try {
            val request =
                Request
                    .Builder()
                    .url(url)
                    .header("User-Agent", agent)
                    .build()
            client.newCall(request).answered(io) { response ->
                val source = response.body?.source()?.takeIf { response.isSuccessful }
                source?.takeIf { !it.request(MOST_BYTES + 1) }?.readByteArray()
            }
        } catch (e: IOException) {
            Log.i(TAG, "A file of the regions did not arrive", e)
            null
        }

    private fun read(bytes: ByteArray): RegionList? =
        try {
            RegionList.read(bytes.direct())
        } catch (e: RegionListException) {
            Log.w(TAG, "The list of regions cannot be read", e)
            null
        }

    companion object {
        @Volatile
        private var shared: RegionFiles? = null

        /** One for the process: the work and the app must see the same files. */
        fun of(context: Context): RegionFiles =
            shared ?: synchronized(this) { shared ?: RegionFiles(context.applicationContext).also { shared = it } }
    }
}
