package app.drawnway

import java.security.MessageDigest
import java.util.Locale

/** Crockford base32: no I, L, O or U, so none of them is mistaken for a digit or another letter. */
private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
private const val BITS = 5
private const val GROUP = 4
private const val KEY_BYTES = 32

/** 52 characters hold the 256 bits of a key, with 4 to spare. */
private const val KEY_CHARS = 52

/** One group more, which tells a code typed wrong. */
private const val CODE_CHARS = KEY_CHARS + GROUP

/** The key as the driver writes it down: 14 groups of 4. */
internal fun recoveryCodeOf(key: ByteArray): String {
    require(key.size == KEY_BYTES) { "a key of $KEY_BYTES bytes" }
    return (base32(key, KEY_CHARS) + checksum(key)).chunked(GROUP).joinToString(" ")
}

/** The key of a code as typed, or null when a character of it is wrong or missing. */
internal fun keyOfRecoveryCode(typed: String): ByteArray? {
    val code =
        typed
            .uppercase(Locale.ROOT)
            .filterNot { it.isWhitespace() || it == '-' }
            .replace('O', '0')
            .replace('I', '1')
            .replace('L', '1')
    if (code.length != CODE_CHARS || code.any { it !in ALPHABET }) return null
    val key = bytesOf(code.take(KEY_CHARS))
    // Written back and compared, so the spare bits are checked too.
    return key.takeIf { base32(it, KEY_CHARS) + checksum(it) == code }
}

private fun checksum(key: ByteArray): String = base32(MessageDigest.getInstance("SHA-256").digest(key), GROUP)

/** The first [length] characters of [bytes], zeros filling the last. */
private fun base32(
    bytes: ByteArray,
    length: Int,
): String =
    buildString(length) {
        for (char in 0 until length) {
            var value = 0
            for (bit in char * BITS until (char + 1) * BITS) {
                val byte = bytes.getOrNull(bit / Byte.SIZE_BITS)?.toInt() ?: 0
                value = (value shl 1) or ((byte shr (Byte.SIZE_BITS - 1 - bit % Byte.SIZE_BITS)) and 1)
            }
            append(ALPHABET[value])
        }
    }

private fun bytesOf(code: String): ByteArray {
    val bytes = ByteArray(KEY_BYTES)
    for (bit in 0 until KEY_BYTES * Byte.SIZE_BITS) {
        val value = ALPHABET.indexOf(code[bit / BITS])
        if ((value shr (BITS - 1 - bit % BITS)) and 1 == 1) {
            val at = bit / Byte.SIZE_BITS
            bytes[at] = (bytes[at].toInt() or (1 shl (Byte.SIZE_BITS - 1 - bit % Byte.SIZE_BITS))).toByte()
        }
    }
    return bytes
}
