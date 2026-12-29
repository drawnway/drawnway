package app.drawnway

import app.drawnway.nav.DavFolder
import app.drawnway.nav.DavLook
import app.drawnway.nav.DavService
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.UUID

private const val OURS = "\"ours\""

@OptIn(ExperimentalCoroutinesApi::class)
class CloudAutoSendTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val asked = mutableListOf<String>()
    private val codes = mutableMapOf<String, Int>()
    private var etag: String? = OURS
    private var reached = true
    private var bytes: Int? = null

    private val answering =
        Interceptor { chain ->
            if (!reached) throw IOException("no network")
            asked += chain.request().method
            Response
                .Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(codes[chain.request().method] ?: 201)
                .message("")
                .apply { etag?.let { header("ETag", it) } }
                .apply { bytes?.let { header("Content-Length", it.toString()) } }
                .body("".toResponseBody())
                .build()
        }

    private val values = mutableMapOf<String, String>()
    private val disk =
        object : TrackerDisk {
            override fun read(key: String): String? = values[key]

            override fun write(values: Map<String, String>) {
                this@CloudAutoSendTest.values.putAll(values)
            }

            override fun clear() = this@CloudAutoSendTest.values.clear()
        }

    private val box =
        object : SecretBox {
            override fun seal(plain: ByteArray): ByteArray = plain.reversedArray()

            override fun open(sealed: ByteArray): ByteArray = sealed.reversedArray()

            override fun destroy() = Unit
        }

    private val queued = mutableListOf<Boolean>()
    private var cancels = 0
    private val queue =
        object : SendQueue {
            override val runs = emptyFlow<Any>()

            override fun send(now: Boolean) {
                queued += now
            }

            override fun cancel() {
                cancels++
            }
        }

    private val vault = CloudVault(disk, box)
    private val changes = MutableStateFlow(1)
    private val waiting by lazy { File(temporary.root, "waiting") }
    private val staged by lazy { File(waiting, STAGED) }

    private fun setUp(mark: String? = OURS) {
        vault.save(DavFolder("https://cloud.example/dav".toHttpUrl(), "me", "not-a-real-password"))
        vault.mark = mark
    }

    private fun TestScope.auto() =
        CloudAutoSend(
            vault,
            queue,
            waiting,
            { file ->
                file.writeText("mine")
                Note.BackupSaved
            },
            changes,
            backgroundScope,
            StandardTestDispatcher(testScheduler),
        )

    private suspend fun TestScope.carry(attempt: Int = 0): Carried {
        val client = OkHttpClient.Builder().addInterceptor(answering).build()
        val service = DavService("Drawnway/test", StandardTestDispatcher(testScheduler), client)
        return carryStaged(waiting, UUID(0, 0), attempt) { sendWaiting(vault, service, it, {}, { 1_000L }) }
    }

    /** The collector lives in the background scope, which advanceUntilIdle() does not wait for. */
    private fun TestScope.settle() {
        advanceTimeBy(20_000L)
        runCurrent()
    }

    private fun stageByHand() {
        vault.auto = true
        waiting.mkdirs()
        staged.writeText("mine")
    }

    @Test
    fun withTheSwitchOffAChangeSendsNothing() =
        runTest {
            setUp()
            auto()
            changes.value = 2
            settle()
            assertTrue(queued.isEmpty())
            assertFalse(staged.exists())
        }

    @Test
    fun turnedOnItSendsSoonAndThenAfterEachChange() =
        runTest {
            setUp()
            val auto = auto()
            settle()
            auto.turn(true)
            assertEquals(listOf(true), queued)
            changes.value = 2
            settle()
            assertEquals(listOf(true, false), queued)
            assertTrue(staged.exists())
        }

    @Test
    fun whatDidNotChangeIsNotStagedAgain() =
        runTest {
            setUp()
            vault.auto = true
            vault.print = "1"
            auto()
            settle()
            assertTrue(queued.isEmpty())
        }

    @Test
    fun whatARestoreChangedIsNotSentBack() =
        runTest {
            setUp()
            vault.auto = true
            vault.print = "1"
            val auto = auto()
            settle()
            auto.restoring {
                changes.value = 2
                Note.BackupRestored
            }
            settle()
            assertTrue(queued.isEmpty())
            assertEquals("2", vault.print)
        }

    @Test
    fun aSendThatEndsWellIsKeptWithItsMoment() =
        runTest {
            setUp()
            stageByHand()
            assertEquals(Carried.Done, carry())
            assertEquals(listOf("HEAD", "PUT", "HEAD", "MOVE", "HEAD"), asked)
            assertEquals(1_000L, vault.sentAt())
            assertNull(vault.problem)
        }

    @Test
    fun aBackupOfAnotherPhoneIsNotWrittenOver() =
        runTest {
            setUp()
            stageByHand()
            etag = "\"theirs\""
            assertEquals(Carried.Failed, carry())
            assertEquals(listOf("HEAD"), asked)
            assertEquals(CloudProblem.Changed, vault.problem)
            assertNull(vault.sentAt())
            assertFalse(staged.exists())
        }

    @Test
    fun ourOwnFileIsKnownByItsSizeWhenItsMarkWasNeverTold() =
        runTest {
            setUp()
            stageByHand()
            etag = "\"new\""
            vault.going = 7
            bytes = 7
            assertEquals(Carried.Done, carry())
            assertEquals("\"new\"", vault.mark)
            assertNull(vault.going)
        }

    @Test
    fun aFileOfAnotherSizeIsNotOurs() =
        runTest {
            setUp()
            stageByHand()
            etag = "\"theirs\""
            vault.going = 7
            bytes = 8
            assertEquals(Carried.Failed, carry())
            assertEquals(CloudProblem.Changed, vault.problem)
        }

    @Test
    fun noAnswerAfterTheSendKeepsWhatIsKnown() {
        setUp()
        vault.going = 7
        vault.learn(DavLook.Failed(CloudProblem.Unreachable))
        assertEquals(OURS, vault.mark)
        assertEquals(7L, vault.going)
    }

    @Test
    fun aCopyGivenUpIsQueuedAgainWhenTheAppOpens() =
        runTest {
            setUp()
            stageByHand()
            vault.print = "1"
            auto()
            settle()
            assertEquals(listOf(false), queued)
        }

    @Test
    fun aRestoreThatFailsLeavesWhatWaitedWaiting() =
        runTest {
            setUp()
            stageByHand()
            val auto = auto()
            settle()
            try {
                auto.restoring { throw IOException("a damaged zip") }
                fail("the failure is for the caller to tell")
            } catch (_: IOException) {
                settle()
            }
            assertTrue(staged.exists())
        }

    @Test
    fun whatWaitedBeforeARestoreStillGoes() =
        runTest {
            setUp()
            stageByHand()
            vault.print = "1"
            val auto = auto()
            settle()
            auto.restoring {
                changes.value = 2
                Note.BackupRestored
            }
            settle()
            assertTrue(staged.exists())
        }

    /** The app may die while a send by hand runs, or while a restore waits for its code. */
    @Test
    fun whatWaitedIsKnownAsNotSentWhileItIsAside() =
        runTest {
            setUp()
            stageByHand()
            vault.print = "1"
            val auto = auto()
            settle()
            auto.aside(done = { true }) { assertNull(vault.print) }
        }

    @Test
    fun aServerThatRestartsIsTriedAgainAndTheCopyStays() =
        runTest {
            for (code in listOf(423, 429, 500, 503)) {
                setUp()
                stageByHand()
                codes["PUT"] = code
                assertEquals("$code", Carried.Retry, carry())
                assertEquals(CloudProblem.Busy, vault.problem)
                assertTrue("$code", staged.exists())
            }
        }

    @Test
    fun aFileThisPhoneNeverKnewIsNotWrittenOver() =
        runTest {
            setUp(mark = null)
            stageByHand()
            carry()
            assertEquals(CloudProblem.Changed, vault.problem)
        }

    @Test
    fun aServerThatMarksNothingIsSentTo() =
        runTest {
            setUp()
            stageByHand()
            etag = null
            assertEquals(Carried.Done, carry())
        }

    @Test
    fun aMissingFileIsFineToWrite() =
        runTest {
            setUp(mark = null)
            stageByHand()
            codes["HEAD"] = 404
            assertEquals(Carried.Done, carry())
        }

    @Test
    fun aServerNotReachedIsTriedAgainAndTheCopyStays() =
        runTest {
            setUp()
            stageByHand()
            reached = false
            assertEquals(Carried.Retry, carry())
            assertEquals(CloudProblem.Unreachable, vault.problem)
            assertTrue(staged.exists())
            assertEquals(Carried.Failed, carry(attempt = 5))
        }

    @Test
    fun aRefusalStops() =
        runTest {
            setUp()
            stageByHand()
            codes["PUT"] = 401
            assertEquals(Carried.Failed, carry())
            assertEquals(CloudProblem.Refused, vault.problem)
            assertFalse(staged.exists())
        }

    @Test
    fun forgettingClearsAll() =
        runTest {
            setUp()
            val auto = auto()
            auto.turn(true)
            vault.problem = CloudProblem.Refused
            vault.forget()
            auto.drop()
            assertTrue(values.isEmpty())
            assertFalse(waiting.exists())
            assertEquals(1, cancels)
        }

    @Test
    fun turnedOffTheWaitingCopyIsDeleted() =
        runTest {
            setUp()
            val auto = auto()
            auto.turn(true)
            auto.turn(false)
            assertFalse(waiting.exists())
            assertEquals(1, cancels)
        }
}
