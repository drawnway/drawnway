package app.drawnway

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** More than two pieces, so the order and the end of them count. */
private const val LARGE = 150_000

class BackupSealTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val key = ByteArray(32) { (it * 7 + 3).toByte() }
    private val content = ByteArray(LARGE) { (it % 251).toByte() }

    private fun sealedFile(): File {
        val plain = temporary.newFile().apply { writeBytes(content) }
        return temporary.newFile().also { sealBackup(plain, it, key) }
    }

    private fun refused(sealed: File) {
        val out = File(temporary.root, "out")
        assertThrows(IOException::class.java) { openSealed(sealed, out, key) }
        assertFalse(out.exists())
    }

    @Test
    fun aCodeGivesBackItsKey() {
        val code = recoveryCodeOf(key)
        assertEquals(14, code.split(" ").size)
        assertArrayEquals(key, keyOfRecoveryCode(code))
    }

    @Test
    fun typingIsForgiven() {
        val zeros = ByteArray(32)
        val typed = recoveryCodeOf(zeros).lowercase().replace('0', 'o').replace(" ", "-")
        assertArrayEquals(zeros, keyOfRecoveryCode(" $typed "))
        val ones = ByteArray(32) { 8 }
        val code = recoveryCodeOf(ones)
        assertArrayEquals(ones, keyOfRecoveryCode(code.replace('1', 'l')))
        assertArrayEquals(ones, keyOfRecoveryCode(code.replace('1', 'I')))
    }

    @Test
    fun oneWrongCharacterIsRefused() {
        val code = recoveryCodeOf(key)
        for (at in listOf(0, 20, code.lastIndex)) {
            val other = if (code[at] == '2') '3' else '2'
            assertNull(keyOfRecoveryCode(code.substring(0, at) + other + code.substring(at + 1)))
        }
        assertNull(keyOfRecoveryCode(code.dropLast(1)))
    }

    @Test
    fun whatIsSealedOpensAgain() {
        val sealed = sealedFile()
        val out = File(temporary.root, "out")
        openSealed(sealed, out, key)
        assertTrue(isSealed(sealed))
        assertFalse(isSealed(out))
        assertArrayEquals(content, out.readBytes())
    }

    @Test
    fun aChangedByteIsRefused() {
        val sealed = sealedFile()
        val bytes = sealed.readBytes()
        bytes[bytes.size / 2] = (bytes[bytes.size / 2] + 1).toByte()
        sealed.writeBytes(bytes)
        refused(sealed)
    }

    @Test
    fun aFileCutBetweenTwoPiecesIsRefused() {
        val sealed = sealedFile()
        // The header and the first two whole pieces.
        sealed.writeBytes(sealed.readBytes().copyOf(23 + 2 * (64 * 1024 + 16)))
        refused(sealed)
    }

    @Test
    fun anotherKeyIsToldApart() {
        val sealed = sealedFile()
        assertTrue(opensWith(sealed, key))
        assertFalse(opensWith(sealed, ByteArray(32)))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun anotherPhoneAsksForTheCodeAndSaysWhatIsWrong() =
        runTest(UnconfinedTestDispatcher()) {
            val unlock = BackupUnlock { null }
            val restored = async { unlock.opened(sealedFile()) { it.readBytes() } }
            assertEquals(UnlockAsk.Code, unlock.ask.value)
            unlock.answer("not a code")
            assertEquals(UnlockAsk.Mistyped, unlock.ask.value)
            unlock.answer(recoveryCodeOf(ByteArray(32)))
            assertEquals(UnlockAsk.OtherCode, unlock.ask.value)
            unlock.answer(recoveryCodeOf(key))
            assertArrayEquals(content, restored.await())
            assertNull(unlock.ask.value)
        }
}
