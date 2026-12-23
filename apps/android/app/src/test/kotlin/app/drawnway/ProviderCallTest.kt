package app.drawnway

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ProviderCallTest {
    @Test
    fun aProviderThatThrowsAnythingIsAFailedRead() {
        assertThrows(IOException::class.java) {
            runBlocking { fromProvider<Unit>(Dispatchers.IO) { throw IllegalStateException("broken") } }
        }
        // The caller goes on: the failure did not cancel its scope.
        runBlocking { assertEquals(1, fromProvider(Dispatchers.IO) { 1 }) }
    }

    @Test(timeout = 10_000)
    fun aProviderThatNeverAnswersIsGivenUpAndToldSo() {
        val release = CountDownLatch(1)
        val wantedAfter = CompletableFuture<Boolean>()
        // The call belongs to a scope that outlives the wait, as the one of the app does.
        val lasting = CoroutineScope(Job())
        runBlocking {
            var failed = false
            try {
                lasting.fromProvider(Dispatchers.IO, limitMs = 100) {
                    release.await()
                    wantedAfter.complete(isActive)
                }
            } catch (_: IOException) {
                failed = true
            }
            assertTrue(failed)
        }
        release.countDown()
        assertFalse(wantedAfter.get(5, TimeUnit.SECONDS))
    }

    @Test(timeout = 10_000)
    fun aLongCopyIsWaitedForWhileItGoesOn() {
        val progress = Progress()
        val slow =
            object : InputStream() {
                private var left = 6

                override fun read(): Int {
                    Thread.sleep(50)
                    return if (left-- > 0) 1 else -1
                }
            }
        runBlocking {
            val read =
                fromProvider(Dispatchers.IO, limitMs = 200, progress = progress) {
                    val input = ProviderInput(slow, progress) { isActive }
                    generateSequence { input.read().takeIf { it >= 0 } }.count()
                }
            assertEquals(6, read)
        }
    }

    @Test
    fun aStreamThatThrowsOrIsNoLongerWantedFailsAsAFileDoes() {
        val broken =
            object : InputStream() {
                override fun read(): Int = throw IllegalStateException("broken")
            }
        assertThrows(IOException::class.java) { ProviderInput(broken) { true }.read() }
        assertThrows(IOException::class.java) { ProviderInput(ByteArrayInputStream(byteArrayOf(1))) { false }.read(ByteArray(1)) }
        assertEquals(1, ProviderInput(ByteArrayInputStream(byteArrayOf(1))) { true }.read())
    }

    @Test
    fun noReadIsStartedOnceNobodyWaits() {
        var reads = 0
        val counted =
            object : InputStream() {
                override fun read(): Int = reads++

                override fun read(
                    bytes: ByteArray,
                    offset: Int,
                    length: Int,
                ): Int = reads++
            }
        val late = ProviderInput(counted) { false }

        assertThrows(IOException::class.java) { late.read() }
        assertThrows(IOException::class.java) { late.read(ByteArray(1)) }
        assertEquals(0, reads)
    }

    @Test
    fun noWriteIsStartedOnceNobodyWaits() {
        val written = ByteArrayOutputStream()
        var wanted = true
        val out = ProviderOutput(written) { wanted }
        out.write(byteArrayOf(1, 2))
        wanted = false

        assertThrows(IOException::class.java) { out.write(3) }
        assertThrows(IOException::class.java) { out.write(byteArrayOf(4)) }
        assertArrayEquals(byteArrayOf(1, 2), written.toByteArray())
    }

    @Test
    fun aDocumentThatThrowsFailsAsAFileDoes() {
        val broken =
            object : OutputStream() {
                override fun write(byte: Int): Unit = throw IllegalStateException("broken")

                override fun flush(): Unit = throw SecurityException("broken")

                override fun close(): Unit = throw IllegalStateException("broken")
            }
        val out = ProviderOutput(broken) { true }

        assertThrows(IOException::class.java) { out.write(1) }
        assertThrows(IOException::class.java) { out.write(byteArrayOf(1)) }
        assertThrows(IOException::class.java) { out.flush() }
        assertThrows(IOException::class.java) { out.close() }
    }
}
