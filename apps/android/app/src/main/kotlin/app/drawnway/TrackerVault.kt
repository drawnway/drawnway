package app.drawnway

import android.content.Context
import androidx.core.content.edit
import java.util.Base64

/** A store of its own: a backup takes the preferences and the routes, never this. */
private const val TRACKER_STORE = "tracker"
private const val KEY_SERVER = "server"
private const val KEY_TOKEN = "token"
private const val KEY_DEVICE = "device"
private const val KEY_DEVICE_NAME = "device_name"

/** Encrypts with a key that never leaves the device. Null when the device cannot. */
internal interface SecretBox {
    fun seal(plain: ByteArray): ByteArray?

    fun open(sealed: ByteArray): ByteArray?

    /** Throws the key away. */
    fun destroy()
}

/** Where the setup is written. */
internal interface TrackerDisk {
    fun read(key: String): String?

    fun write(values: Map<String, String>)

    fun clear()
}

internal class PreferencesDisk(
    context: Context,
    private val name: String = TRACKER_STORE,
) : TrackerDisk {
    private val appContext = context.applicationContext
    private val store by lazy { appContext.getSharedPreferences(name, Context.MODE_PRIVATE) }

    override fun read(key: String): String? = store.getString(key, null)

    override fun write(values: Map<String, String>) {
        store.edit { values.forEach { (key, value) -> putString(key, value) } }
    }

    override fun clear() {
        store.edit { clear() }
    }
}

/** The server, the token and the device of the driver. Only the token is secret, and it is encrypted. */
internal class TrackerVault(
    private val disk: TrackerDisk,
    private val box: SecretBox,
) {
    /** What was set up, without touching the key. */
    fun setup(): TrackerState {
        val server = disk.read(KEY_SERVER) ?: return TrackerState()
        val id = disk.read(KEY_DEVICE)?.toLongOrNull()
        val device = id?.let { TrackerDevice(it, disk.read(KEY_DEVICE_NAME) ?: it.toString()) }
        return TrackerState(server = server, device = device)
    }

    fun token(): String? {
        val sealed =
            try {
                disk.read(KEY_TOKEN)?.let { Base64.getDecoder().decode(it) }
            } catch (_: IllegalArgumentException) {
                null
            }
        return sealed?.let(box::open)?.decodeToString()
    }

    /** Replaces the whole setup. False, with nothing kept, when the token cannot be encrypted. */
    fun save(
        server: String,
        token: String,
    ): Boolean {
        disk.clear()
        val sealed = box.seal(token.encodeToByteArray()) ?: return false
        disk.write(mapOf(KEY_SERVER to server, KEY_TOKEN to Base64.getEncoder().encodeToString(sealed)))
        return true
    }

    fun pick(device: TrackerDevice) = disk.write(mapOf(KEY_DEVICE to device.id.toString(), KEY_DEVICE_NAME to device.name))

    fun forget() {
        disk.clear()
        box.destroy()
    }
}
