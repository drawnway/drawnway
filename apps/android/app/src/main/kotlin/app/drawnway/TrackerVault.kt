package app.drawnway

import android.content.Context
import androidx.core.content.edit
import app.drawnway.core.Point
import java.util.Base64

/** A store of its own: a backup takes the preferences and the routes, never this. */
private const val TRACKER_STORE = "tracker"
private const val KEY_SERVER = "server"
private const val KEY_TOKEN = "token"
private const val KEY_DEVICE = "device"
private const val KEY_SEEN = "seen"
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
        return TrackerState(server = server, device = device, car = device?.let { disk.read(KEY_SEEN)?.let(::sightingOf) })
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

    /** Another vehicle is somewhere else: where the one before was goes away. */
    fun pick(device: TrackerDevice) = disk.write(mapOf(KEY_DEVICE to device.id.toString(), KEY_DEVICE_NAME to device.name, KEY_SEEN to ""))

    /** Keeps where the vehicle was last seen, or wipes it with null. */
    fun seen(car: Sighting?) = disk.write(mapOf(KEY_SEEN to car?.let { "${it.point.lat} ${it.point.lng} ${it.seenAtMs}" }.orEmpty()))

    fun forget() {
        disk.clear()
        box.destroy()
    }
}

/** The place and the time as kept. Not the speed: that was of the moment. */
private fun sightingOf(kept: String): Sighting? {
    val parts = kept.split(' ')
    val lat = parts.getOrNull(0)?.toDoubleOrNull()
    val lng = parts.getOrNull(1)?.toDoubleOrNull()
    val at = parts.getOrNull(2)?.toLongOrNull()
    return if (lat != null && lng != null && at != null) Sighting(Point(lat, lng), at) else null
}
