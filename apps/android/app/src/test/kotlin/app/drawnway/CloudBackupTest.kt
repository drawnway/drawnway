package app.drawnway

import app.drawnway.nav.DavService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.emptyFlow
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

private const val FOLDER = "https://cloud.example/dav/files/me"
private const val PASSWORD = "not-a-real-password"

private object NoQueue : SendQueue {
    override val runs = emptyFlow<Any>()

    override fun send(now: Boolean) = Unit

    override fun cancel() = Unit
}

class CloudBackupTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val asked = mutableListOf<Request>()
    private val codes = mutableMapOf<String, Int>()

    /** Answers on the spot, so no request leaves the test. */
    private val answering =
        Interceptor { chain ->
            asked += chain.request()
            Response
                .Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(codes[chain.request().method] ?: 201)
                .message("")
                .body("a backup".toResponseBody("application/zip".toMediaType()))
                .build()
        }

    private val values = mutableMapOf<String, String>()
    private val disk =
        object : TrackerDisk {
            override fun read(key: String): String? = values[key]

            override fun write(values: Map<String, String>) {
                this@CloudBackupTest.values.putAll(values)
            }

            override fun clear() = this@CloudBackupTest.values.clear()
        }

    /** Stands in for the Keystore, which a JVM does not have. */
    private val box =
        object : SecretBox {
            override fun seal(plain: ByteArray): ByteArray = plain.reversedArray()

            override fun open(sealed: ByteArray): ByteArray = sealed.reversedArray()

            override fun destroy() = Unit
        }

    private var restored: String? = null
    private var writes = true

    private val cloud by lazy {
        CloudBackup(
            CloudVault(disk, box),
            DavService("Drawnway/test", Dispatchers.Unconfined, OkHttpClient.Builder().addInterceptor(answering).build()),
            BackupFiles(
                temporary.root,
                save = { file ->
                    if (!writes) throw IOException("full")
                    file.writeText("mine")
                    Note.BackupSaved
                },
                restore = { file ->
                    restored = file.readText()
                    Note.BackupRestored
                },
            ),
            CloudAutoSend(
                CloudVault(disk, box),
                NoQueue,
                temporary.newFolder("waiting"),
                { file ->
                    file.writeText("mine")
                    Note.BackupSaved
                },
                emptyFlow(),
                CoroutineScope(Dispatchers.Unconfined),
                Dispatchers.Unconfined,
            ),
            CoroutineScope(Dispatchers.Unconfined),
            Dispatchers.Unconfined,
            nowMs = { 1_000L },
            log = {},
        )
    }

    private val shown get() = cloud.actions.state.value

    private fun connect() = cloud.actions.connect(FOLDER, "me", PASSWORD)

    @Test
    fun aFolderThatOpensIsKeptWithItsPasswordEncrypted() {
        connect()
        assertEquals("PROPFIND", asked.single().method)
        assertEquals("$FOLDER/", asked.single().url.toString())
        assertEquals(FOLDER, shown.server)
        assertFalse(shown.busy)
        assertTrue(values.isNotEmpty() && values.values.none { PASSWORD in it })
    }

    @Test
    fun aBackupTakesThePlaceOfTheOldOneOnlyOnceItIsWhole() {
        connect()
        asked.clear()
        cloud.actions.save()
        // The last one asks how the server marks the file just sent.
        assertEquals(listOf("PUT", "MOVE", "HEAD"), asked.map { it.method })
        // Of this phone alone, so another sending to the same folder does not write into it.
        val part = asked.first().url.toString()
        assertTrue(part, Regex("""\Q$FOLDER\E/drawnway-backup-[0-9a-f]{8}\.zip\.part""").matches(part))
        assertEquals("$FOLDER/drawnway-backup.zip", asked[1].header("Destination"))
        assertEquals(Note.BackupSaved, shown.note)
        assertEquals(
            "nothing is left in the cache",
            emptyList<String>(),
            temporary.root
                .list()
                .orEmpty()
                .filter { it.endsWith(".zip") },
        )

        asked.clear()
        codes["PUT"] = 507
        cloud.actions.save()
        assertEquals(listOf("PUT"), asked.map { it.method })
        assertEquals(CloudProblem.BadAnswer, shown.problem)
        assertNull(shown.note)
    }

    @Test
    fun aFolderGoneSinceItWasSetUpIsToldAsThat() {
        connect()
        // A server answers a file sent to a folder it does not have with a conflict, and not with a missing file.
        codes["PUT"] = 409
        cloud.actions.save()
        assertEquals(CloudProblem.NoFolder, shown.problem)
    }

    @Test
    fun aConflictOnDeletingDoesNotSayTheBackupIsGone() {
        connect()
        codes["DELETE"] = 409
        cloud.actions.delete()
        assertEquals(CloudProblem.BadAnswer, shown.problem)
    }

    @Test
    fun theBackupOfTheServerIsRestored() {
        connect()
        cloud.actions.restore()
        assertEquals("a backup", restored)
        assertEquals(Note.BackupRestored, shown.note)
    }

    @Test
    fun withNoBackupThereNothingIsRestored() {
        connect()
        codes["GET"] = 404
        cloud.actions.restore()
        assertEquals(CloudProblem.NoBackup, shown.problem)
        assertNull(restored)
    }

    @Test
    fun whatIsRefusedIsNotKept() {
        codes["PROPFIND"] = 401
        connect()
        assertEquals(CloudProblem.Refused, shown.problem)
        assertNull(shown.server)
        assertTrue(values.isEmpty())
    }

    @Test
    fun aPasswordNeverGoesOverAPlainConnection() {
        cloud.actions.connect("http://cloud.example/dav", "me", PASSWORD)
        assertEquals(CloudProblem.BadAddress, shown.problem)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun aBackupThatCannotBeWrittenIsNotSent() {
        connect()
        asked.clear()
        writes = false
        cloud.actions.save()
        assertEquals(CloudProblem.Backup, shown.problem)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun forgettingWipesTheServer() {
        connect()
        cloud.actions.forget()
        assertNull(shown.server)
        assertTrue(values.isEmpty())
    }

    @Test
    fun theMomentOfTheLastSendIsKeptAndABackupNotSentDoesNotChangeIt() {
        connect()
        assertNull(shown.sentAt)
        cloud.actions.save()
        assertEquals(1_000L, shown.sentAt)
        assertEquals(1_000L, CloudVault(disk, box).sentAt())
        codes["PUT"] = 507
        cloud.actions.save()
        assertEquals(1_000L, shown.sentAt)
    }

    @Test
    fun theBackupIsDeletedFromTheServerAndTheServerStaysSetUp() {
        connect()
        cloud.actions.save()
        asked.clear()
        cloud.actions.delete()
        assertEquals("DELETE $FOLDER/drawnway-backup.zip", asked.single().run { "$method $url" })
        assertEquals(Note.CloudCopyDeleted, shown.note)
        assertEquals(FOLDER, shown.server)
        assertNull(shown.sentAt)
        assertNull(CloudVault(disk, box).sentAt())
    }

    @Test
    fun aBackupDeletedIsNotPutBackByTheNextChange() {
        connect()
        cloud.actions.turnAuto(true)
        assertTrue(shown.auto)
        cloud.actions.delete()
        assertFalse(shown.auto)
        assertFalse(CloudVault(disk, box).auto)
    }

    @Test
    fun aBackupTheServerDoesNotDeleteIsStillThere() {
        connect()
        cloud.actions.save()
        codes["DELETE"] = 403
        cloud.actions.delete()
        assertEquals(CloudProblem.Refused, shown.problem)
        assertEquals(1_000L, shown.sentAt)
    }
}
