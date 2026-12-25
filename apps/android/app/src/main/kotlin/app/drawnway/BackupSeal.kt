package app.drawnway

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

private const val TRANSFORMATION = "AES/GCM/NoPadding"
private const val KEY_BYTES = 32
private const val NONCE_BYTES = 12
private const val TAG_BITS = 128
private const val TAG_BYTES = TAG_BITS / 8
private const val CHECK_BYTES = 4

/**
 * Sealed a piece at a time, each with a tag of its own: the phone's AES-GCM holds all it works
 * on in memory, and a backup can be far larger than that.
 */
private const val PIECE_BYTES = 64 * 1024

/** "DWSEAL" and the version of the layout. */
private val MAGIC = "DWSEAL".toByteArray() + 1.toByte()
private val HEADER_BYTES = MAGIC.size + CHECK_BYTES + NONCE_BYTES

/** A new key for the copies. */
internal fun newBackupKey(): ByteArray = ByteArray(KEY_BYTES).also(SecureRandom()::nextBytes)

/** Whether a file is a sealed backup. A plain one is a zip and never begins this way. */
internal fun isSealed(file: File): Boolean =
    file.inputStream().use { input ->
        input.readPiece(MAGIC.size).contentEquals(MAGIC)
    }

/** Whether [key] is the one a sealed file was made with. Tells a wrong code from a damaged file. */
internal fun opensWith(
    file: File,
    key: ByteArray,
): Boolean {
    val header = file.inputStream().use { it.readPiece(HEADER_BYTES) }
    return header.size == HEADER_BYTES && header.copyOfRange(MAGIC.size, MAGIC.size + CHECK_BYTES).contentEquals(keyCheck(key))
}

/** Writes [plain] to [sealed], encrypted with [key]: a header, then the pieces, each with its tag. */
@Throws(IOException::class)
internal fun sealBackup(
    plain: File,
    sealed: File,
    key: ByteArray,
) {
    val nonce = ByteArray(NONCE_BYTES).also(SecureRandom()::nextBytes)
    val header = MAGIC + keyCheck(key) + nonce
    plain.inputStream().use { input ->
        sealed.outputStream().use { output ->
            output.write(header)
            pieces(input, output, PIECE_BYTES) { piece, number, last -> crypt(Cipher.ENCRYPT_MODE, key, header, piece, number, last) }
        }
    }
}

/**
 * Writes what [sealed] holds to [plain]. Throws when the file was changed, cut short or made
 * with another key, and leaves no [plain] then.
 */
@Throws(IOException::class)
internal fun openSealed(
    sealed: File,
    plain: File,
    key: ByteArray,
) {
    var done = false
    try {
        sealed.inputStream().use { input ->
            val header = input.readPiece(HEADER_BYTES)
            if (header.size != HEADER_BYTES || !header.copyOf(MAGIC.size).contentEquals(MAGIC)) throw IOException("not a sealed backup")
            plain.outputStream().use { output ->
                pieces(input, output, PIECE_BYTES + TAG_BYTES) { piece, number, last ->
                    crypt(Cipher.DECRYPT_MODE, key, header, piece, number, last)
                }
            }
        }
        done = true
    } finally {
        if (!done) plain.delete()
    }
}

/** Reads piece by piece, telling each whether it is the last, so a file cut between two is refused. */
private fun pieces(
    input: InputStream,
    output: OutputStream,
    size: Int,
    work: (piece: ByteArray, number: Int, last: Boolean) -> ByteArray,
) {
    var piece = input.readPiece(size)
    var number = 0
    do {
        val next = input.readPiece(size)
        output.write(work(piece, number, next.isEmpty()))
        piece = next
        number += 1
    } while (piece.isNotEmpty())
}

/** The header, the number of the piece and whether it is the last are all checked with its tag. */
private fun crypt(
    mode: Int,
    key: ByteArray,
    header: ByteArray,
    piece: ByteArray,
    number: Int,
    last: Boolean,
): ByteArray =
    try {
        // Each piece has its own nonce: the one of the file, with the number of the piece over its end.
        val nonce = header.copyOfRange(header.size - NONCE_BYTES, header.size)
        for (byte in 0 until Int.SIZE_BYTES) {
            val at = nonce.lastIndex - byte
            nonce[at] = (nonce[at].toInt() xor (number ushr (byte * Byte.SIZE_BITS))).toByte()
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(header)
        cipher.updateAAD(byteArrayOf(if (last) 1 else 0))
        cipher.doFinal(piece)
    } catch (e: GeneralSecurityException) {
        throw IOException("the backup is damaged", e)
    }

private fun keyCheck(key: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-256").digest("drawnway key check".toByteArray() + key).copyOf(CHECK_BYTES)

/** Up to [size] bytes, fewer only at the end. */
private fun InputStream.readPiece(size: Int): ByteArray {
    val piece = ByteArray(size)
    var filled = 0
    while (filled < size) {
        val read = read(piece, filled, size - filled)
        if (read < 0) return piece.copyOf(filled)
        filled += read
    }
    return piece
}
