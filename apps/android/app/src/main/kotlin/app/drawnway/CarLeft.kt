package app.drawnway

import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import app.drawnway.core.LocationFix
import app.drawnway.core.Point

/** Slower than this the vehicle is being parked, or the driver is already on foot. */
private const val PARKING_MPS = 2.5

/** Nobody walks this fast: the vehicle is being driven. */
private const val DRIVING_MPS = 5.0

/**
 * Where the vehicle was left on this trip, told by the car's sound going away while it stood.
 * The driver often parks before the destination, or ends the trip some way on foot from the
 * car. Sound that comes back, or driving on, says the car was not left there after all.
 */
internal class CarLeft {
    private var last: Point? = null
    private var slow = false
    private var driven = false

    @get:Synchronized
    var at: Point? = null
        private set

    @Synchronized
    fun reset() {
        last = null
        slow = false
        driven = false
        at = null
    }

    fun saw(fix: LocationFix) = saw(Point(fix.lat, fix.lng), fix.speedMps)

    @Synchronized
    fun saw(
        point: Point,
        speedMps: Double?,
    ) {
        last = point
        // With no speed nothing is known of standing or driving.
        slow = speedMps != null && speedMps <= PARKING_MPS
        if (speedMps != null && speedMps >= DRIVING_MPS) {
            driven = true
            at = null
        }
    }

    /** Before any driving it is the headphones of someone on foot, not a car. */
    @Synchronized
    fun soundGone() {
        if (driven && slow) at = last
    }

    @Synchronized
    fun soundBack() {
        at = null
    }
}

/**
 * Tells [left] when a Bluetooth sound output comes and goes. The list of outputs needs no
 * permission, and neither the name nor the address of the device is read.
 */
internal class CarSound(
    private val audio: AudioManager?,
    private val left: CarLeft,
) : AudioDeviceCallback() {
    private var watching = false

    fun start() {
        left.reset()
        if (watching) return
        watching = true
        audio?.registerAudioDeviceCallback(this, Handler(Looper.getMainLooper()))
    }

    fun stop() {
        if (!watching) return
        watching = false
        audio?.unregisterAudioDeviceCallback(this)
    }

    override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
        if (added.any { it.isBluetoothSound() }) left.soundBack()
    }

    override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
        if (removed.any { it.isBluetoothSound() }) left.soundGone()
    }
}

private fun AudioDeviceInfo.isBluetoothSound() = isSink && type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
