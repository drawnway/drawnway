package app.drawnway.region

import app.drawnway.core.RegionEntry
import app.drawnway.core.RegionFile
import app.drawnway.core.RegionFileKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream

class RegionFetchTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val roads = ByteArray(300_000) { (it * 31 % 251).toByte() }
    private val places = ByteArray(2_000) { (it % 7).toByte() }
    private val published = mutableMapOf("sp/roads.tar.gz" to packed(roads), "sp/places.db" to places)
    private val ranges = mutableListOf<String?>()
    private var knowsRanges = true
    private var online = true
    private var gone = false
    private var room = Long.MAX_VALUE

    /** Answers on the spot, so no request leaves the test. */
    private val server =
        Interceptor { chain ->
            if (!online) throw IOException("no network")
            val asked = chain.request().header("Range")
            ranges += asked
            val file =
                published.getValue(
                    chain
                        .request()
                        .url.encodedPath
                        .removePrefix("/"),
                )
            val (from, to) =
                asked
                    .orEmpty()
                    .removePrefix("bytes=")
                    .split("-")
                    .map(String::toInt)
            val piece = if (knowsRanges) file.copyOfRange(minOf(from, file.size), minOf(to + 1, file.size)) else file
            Response
                .Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(
                    if (gone) {
                        404
                    } else if (knowsRanges) {
                        206
                    } else {
                        200
                    },
                ).message("")
                .body(piece.toResponseBody())
                .build()
        }

    private val store by lazy { RegionStore(folder.root) }
    private val fetch by lazy {
        val client = OkHttpClient.Builder().addInterceptor(server).build()
        RegionFetch(client, "https://files.invalid/", "Drawnway/test", store, Dispatchers.Unconfined) { room }
    }

    private fun entry(made: String = "2026-12-22"): RegionEntry {
        val packed = published.getValue("sp/roads.tar.gz")
        return RegionEntry(
            id = "br-sp",
            country = "BR",
            name = "São Paulo",
            made = made,
            files =
                listOf(
                    RegionFile(RegionFileKind.ROADS, "sp/roads.tar.gz", packed.size.toULong(), roads.size.toULong(), hash(packed)),
                    RegionFile(RegionFileKind.PLACES, "sp/places.db", places.size.toULong(), places.size.toULong(), hash(places)),
                ),
        )
    }

    @Test
    fun aRegionArrivesUnpackedAndIsReady() =
        runTest {
            val told = mutableListOf<Long>()
            val entry = entry()
            assertNull(fetch.fetch(entry) { told += it })
            val ready = store.ready().single()
            assertArrayEquals(roads, ready.file(RegionFileKind.ROADS)?.readBytes())
            assertArrayEquals(places, ready.file(RegionFileKind.PLACES)?.readBytes())
            assertNull(ready.file(RegionFileKind.MAP))
            assertEquals("BR" to "São Paulo", ready.country to ready.name)
            assertEquals(entry.downloadBytes(), told.last())
            assertEquals(told.sorted(), told)
        }

    @Test
    fun aDownloadCutShortGoesOnFromWhereItStopped() =
        runTest {
            val entry = entry()
            val part = store.partOf(store.folderOf(entry).apply { mkdirs() }, entry.files.first())
            part.writeBytes(published.getValue("sp/roads.tar.gz").copyOf(1_000))
            assertEquals(1_000L, store.begun(entry))
            assertNull(fetch.fetch(entry) {})
            assertTrue(ranges.first().orEmpty().startsWith("bytes=1000-"))
            assertArrayEquals(
                roads,
                store
                    .ready()
                    .single()
                    .file(RegionFileKind.ROADS)
                    ?.readBytes(),
            )
        }

    @Test
    fun aServerThatSendsTheWholeFileStartsItAgain() =
        runTest {
            knowsRanges = false
            val entry = entry()
            store.partOf(store.folderOf(entry).apply { mkdirs() }, entry.files.first()).writeBytes(ByteArray(1_000))
            assertNull(fetch.fetch(entry) {})
            assertArrayEquals(
                roads,
                store
                    .ready()
                    .single()
                    .file(RegionFileKind.ROADS)
                    ?.readBytes(),
            )
        }

    @Test
    fun aFileThatIsNotTheOnePublishedIsThrownAway() =
        runTest {
            val entry = entry()
            published["sp/roads.tar.gz"] = published.getValue("sp/roads.tar.gz").also { it[500] = (it[500] + 1).toByte() }
            assertEquals(RegionProblem.Broken, fetch.fetch(entry) {})
            assertTrue(store.ready().isEmpty())
            assertEquals(0L, store.begun(entry))
        }

    @Test
    fun aFileThatUnpacksToMoreThanItSaysIsRefused() =
        runTest {
            val honest = entry()
            val entry = honest.copy(files = honest.files.map { it.copy(unpacked = 1_000uL) })
            assertEquals(RegionProblem.Broken, fetch.fetch(entry) {})
            assertTrue(store.ready().isEmpty())
        }

    @Test
    fun aFileThatIsGoneOrCannotBeUnpackedIsNotWaitedFor() =
        runTest {
            gone = true
            val entry = entry()
            store.partOf(store.folderOf(entry).apply { mkdirs() }, entry.files.first()).writeBytes(ByteArray(1_000))
            assertEquals(RegionProblem.Broken, fetch.fetch(entry) {})
            assertEquals(0L, store.begun(entry))

            gone = false
            published["sp/roads.tar.gz"] = published.getValue("sp/roads.tar.gz").let { it.copyOf(it.size / 2) }
            assertEquals(RegionProblem.Broken, fetch.fetch(entry()) {})
            assertTrue(
                store
                    .folderOf(entry)
                    .listFiles()
                    .orEmpty()
                    .none { it.name.endsWith(".tmp") },
            )
        }

    @Test
    fun aRegionKeepsTheListItWasReadFromWhenANewerOneArrivesMeanwhile() =
        runTest {
            val list = byteArrayOf(1, 2)
            store.keepList(list)
            assertNull(fetch.fetch(entry(), list) { store.keepList(byteArrayOf(3)) })
            assertArrayEquals(list, store.ready().single().covers())
        }

    @Test
    fun aFilePublishedAgainOnTheSameDayIsBroughtAgain() =
        runTest {
            fetch.fetch(entry()) {}
            val old = store.ready().single().folder
            published["sp/roads.tar.gz"] = packed(places)
            val again = entry()
            fetch.fetch(again) { assertEquals("what is in use is not written over", old, store.ready().single().folder) }
            assertNull(fetch.fetch(again.copy(files = again.files.map { it.copy(unpacked = 300_000uL) })) {})
            assertEquals(
                "the old folder went with its files",
                1,
                store
                    .folderOf(again)
                    .parentFile
                    ?.list()
                    ?.size,
            )
            assertArrayEquals(
                places,
                store
                    .ready()
                    .single()
                    .file(RegionFileKind.ROADS)
                    ?.readBytes(),
            )
        }

    @Test
    fun whatWasBegunOfAnOlderRegionIsDroppedAndAWholeOneIsNot() =
        runTest {
            val whole = entry(made = "2026-10-01")
            fetch.fetch(whole) {}
            val begun = entry(made = "2026-11-01")
            store.partOf(store.folderOf(begun).apply { mkdirs() }, begun.files.first()).writeBytes(ByteArray(10))

            store.dropBegunBefore(entry())

            assertFalse(store.folderOf(begun).exists())
            assertEquals("2026-10-01", store.ready().single().made)
        }

    @Test
    fun aRegionWithAFileMissingIsNeverMarkedReady() {
        val entry = entry()
        store.folderOf(entry).mkdirs()
        assertThrows(IOException::class.java) { store.finish(entry, null) }
        assertTrue(store.ready().isEmpty())
    }

    @Test
    fun withNoRoomNothingIsAskedFor() =
        runTest {
            room = 1_000
            assertEquals(RegionProblem.NoSpace, fetch.fetch(entry()) {})
            assertTrue(ranges.isEmpty())
        }

    @Test
    fun theOldRegionServesUntilTheNewOneIsWhole() =
        runTest {
            fetch.fetch(entry()) {}
            val next = entry(made = "2027-01-20")
            online = false
            assertEquals(RegionProblem.Network, fetch.fetch(next) {})
            assertEquals("2026-12-22", store.ready().single().made)
            online = true
            assertNull(fetch.fetch(next) {})
            assertEquals("2027-01-20", store.ready().single().made)
            assertFalse(File(folder.root, "br-sp/2026-12-22").exists())
        }

    @Test
    fun aDeletedRegionLeavesNothing() =
        runTest {
            fetch.fetch(entry()) {}
            store.keepList(byteArrayOf(1))
            store.delete("br-sp")
            assertTrue(store.ready().isEmpty())
            assertFalse(File(folder.root, "br-sp").exists())
            assertArrayEquals(byteArrayOf(1), store.list())
        }

    private fun packed(bytes: ByteArray): ByteArray =
        ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()

    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
