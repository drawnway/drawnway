package app.drawnway

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BackupUnlockTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun `putting the question of the code away is no failure of the backup`() =
        runTest {
            val plain = folder.newFile("plain.zip").apply { writeText("a backup") }
            val sealed = folder.newFile("sealed.zip")
            sealBackup(plain, sealed, ByteArray(32) { it.toByte() })
            val unlock = BackupUnlock { null }

            val opening = async(start = CoroutineStart.UNDISPATCHED) { runCatching { unlock.opened(sealed) { it.readText() } } }
            assertEquals(UnlockAsk.Code, unlock.ask.value)
            unlock.dismiss()

            assertTrue(opening.await().exceptionOrNull() is RestorePutAway)
            assertEquals(null, unlock.ask.value)
        }
}
