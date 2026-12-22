package app.drawnway

import okio.Buffer
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class MapTrafficTest {
    private fun answer(bytes: Long) = Buffer().write(ByteArray(bytes.toInt()))

    /** Reads an answer to its end or to the limit, and says how many bytes came through. */
    private fun drain(
        budget: DownloadBudget,
        bytes: Long,
    ): Long {
        val source = CountedSource(answer(bytes), budget).buffer()
        val sink = Buffer()
        var read = 0L
        try {
            while (true) {
                val step = source.read(sink, CHUNK)
                if (step < 0) break
                read += step
            }
        } catch (_: IOException) {
            // The limit. What came through before it is what counts.
        }
        return read
    }

    @Test
    fun withNoDownloadUnderWayNothingIsCountedOrRefused() {
        val budget = DownloadBudget()
        assertFalse(budget.spent())
        assertEquals(MEGABYTE, drain(budget, MEGABYTE))
    }

    @Test
    fun anAnswerIsReadToTheLimitAndNotAByteFurther() {
        val budget = DownloadBudget()
        budget.open(LIMIT)
        assertEquals(LIMIT, drain(budget, MEGABYTE))
        assertTrue(budget.spent())
        // The next answer is refused at its first byte.
        val next = CountedSource(answer(1), budget)
        assertThrows(IOException::class.java) { next.read(Buffer(), 1) }
    }

    @Test
    fun answersArrivingAtOnceShareOneLimit() {
        val budget = DownloadBudget()
        budget.open(LIMIT)
        val total = AtomicLong()
        val together = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(ANSWERS)
        repeat(ANSWERS) {
            pool.execute {
                together.await()
                total.addAndGet(drain(budget, MEGABYTE))
            }
        }
        together.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(WAIT_S, TimeUnit.SECONDS))
        assertTrue("read ${total.get()}", total.get() <= LIMIT)
        // Not far under it either: the limit is used, not feared.
        assertTrue("read ${total.get()}", total.get() > LIMIT - ANSWERS * CHUNK)
    }

    @Test
    fun whatAnAnswerDidNotUseGoesBackToTheAllowance() {
        val allowance = Allowance(100)
        assertEquals(100, allowance.reserve(500))
        assertEquals(0, allowance.reserve(1))
        allowance.giveBack(40)
        assertEquals(40, allowance.reserve(500))
        assertTrue(allowance.spent())
    }

    @Test
    fun theNextDownloadStartsWithAllItMayReadAndTheMapIsFreeBetweenTwo() {
        val budget = DownloadBudget()
        budget.open(10)
        val late = budget.current
        assertEquals(10, drain(budget, 100))
        budget.close()
        assertFalse(budget.spent())
        assertEquals(1_000, drain(budget, 1_000))
        budget.open(10)
        // An answer of the download before, still arriving, takes nothing from this one.
        late?.giveBack(5)
        assertEquals(10, drain(budget, 100))
    }

    @Test
    fun anAnswerStillArrivingAfterItsDownloadStoppedKeepsToThatDownloadsLimit() {
        val budget = DownloadBudget()
        budget.open(LIMIT)
        val late = CountedSource(answer(MEGABYTE), budget)
        val sink = Buffer()
        assertEquals(CHUNK, late.read(sink, CHUNK))
        budget.close()
        // Closed, and still counted: it reads on to the limit it began under, and stops there.
        var read = CHUNK
        assertThrows(IOException::class.java) {
            while (true) read += late.read(sink, CHUNK)
        }
        assertEquals(LIMIT, read)
        // The next download has all of its own, and the late answer takes none of it.
        budget.open(10)
        assertThrows(IOException::class.java) { late.read(sink, 1) }
        assertEquals(10, drain(budget, 100))
    }

    private companion object {
        const val CHUNK = 8_192L
        const val MEGABYTE = 1_048_576L
        const val LIMIT = 300_000L
        const val ANSWERS = 8
        const val WAIT_S = 20L
    }
}
