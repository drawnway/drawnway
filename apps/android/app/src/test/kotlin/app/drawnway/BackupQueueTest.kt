package app.drawnway

import androidx.work.ExistingWorkPolicy
import androidx.work.WorkInfo.State
import app.drawnway.nav.endPrint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class BackupQueueTest {
    @Test
    fun `a copy that comes while another is being sent gets a run of its own`() {
        assertEquals(ExistingWorkPolicy.APPEND_OR_REPLACE, policyBeside(listOf(State.RUNNING)))
    }

    @Test
    fun `a run yet to begin takes the copy of now, so none is added`() {
        assertEquals(ExistingWorkPolicy.KEEP, policyBeside(listOf(State.ENQUEUED)))
        assertEquals(ExistingWorkPolicy.KEEP, policyBeside(listOf(State.RUNNING, State.BLOCKED)))
        assertEquals(ExistingWorkPolicy.KEEP, policyBeside(listOf(State.SUCCEEDED)))
        assertEquals(ExistingWorkPolicy.KEEP, policyBeside(emptyList()))
    }

    @Test
    fun `a backup is told by its end, sent whole or only its last part`() {
        val whole = ByteArray(300_000) { (it * 31 % 251).toByte() }
        val lastPart = whole.copyOfRange(whole.size - 64 * 1024, whole.size)
        val other = whole.copyOf().also { it[it.size - 1] = 9 }

        assertEquals(whole.inputStream().endPrint(), lastPart.inputStream().endPrint())
        assertNotEquals(whole.inputStream().endPrint(), other.inputStream().endPrint())
        assertNotEquals("mine".byteInputStream().endPrint(), "ours".byteInputStream().endPrint())
    }
}
