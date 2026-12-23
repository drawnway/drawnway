package app.drawnway

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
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
}
