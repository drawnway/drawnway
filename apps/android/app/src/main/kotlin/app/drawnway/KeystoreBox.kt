package app.drawnway

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val TAG = "KeystoreBox"
private const val KEYSTORE = "AndroidKeyStore"
private const val TRACKER_KEY = "drawnway.tracker"
private const val TRANSFORMATION = "AES/GCM/NoPadding"
private const val KEY_BITS = 256
private const val IV_BYTES = 12
private const val TAG_BITS = 128

/** AES-GCM with a key of the Android Keystore. What is sealed is the IV followed by the cipher text. */
internal class KeystoreBox(
    /** The name of the key. Each secret has its own, so forgetting one leaves the others. */
    private val alias: String = TRACKER_KEY,
) : SecretBox {
    override fun seal(plain: ByteArray): ByteArray? =
        guarded {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            // The Keystore picks the IV itself, a new one each time.
            cipher.init(Cipher.ENCRYPT_MODE, existingKey() ?: newKey())
            cipher.iv + cipher.doFinal(plain)
        }

    override fun open(sealed: ByteArray): ByteArray? =
        guarded {
            existingKey()?.takeIf { sealed.size > IV_BYTES }?.let { key ->
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
                cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
            }
        }

    override fun destroy() {
        guarded { keystore().deleteEntry(alias) }
    }

    private fun keystore(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private fun existingKey(): SecretKey? = keystore().getKey(alias, null) as? SecretKey

    private fun newKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec
                .Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_BITS)
                .build(),
        )
        return generator.generateKey()
    }

    /** Keystores fail in their own ways on some devices. Only the class of a failure is logged. */
    private fun <T> guarded(work: () -> T): T? =
        try {
            work()
        } catch (e: GeneralSecurityException) {
            failed(e)
        } catch (e: ProviderException) {
            failed(e)
        } catch (e: IOException) {
            failed(e)
        }

    private fun failed(e: Exception): Nothing? {
        Log.w(TAG, "The keystore failed (${e.javaClass.simpleName})")
        return null
    }
}
