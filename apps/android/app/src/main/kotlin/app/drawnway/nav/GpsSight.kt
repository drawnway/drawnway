package app.drawnway.nav

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch

/** How long the first position may take before the driver is told. The same wait as during a trip. */
private const val PATIENCE_MS = 10_000L

/** What the GPS has to say before a trip. */
enum class GpsSight {
    /** Being looked for, or not allowed: nothing to tell yet. */
    Unknown,

    /** Location is off on the device. */
    Off,

    /** On, but no position came. */
    Silent,

    Seen,
}

/**
 * Looks for the first position while collected, on the main thread, and then lets the GPS rest.
 * It also wakes the receiver up, so that a trip started right after finds it ready.
 */
internal fun Context.gpsSight(): Flow<GpsSight> =
    callbackFlow {
        val source = LocationSource(this@gpsSight)
        var waiting: Job? = null

        fun look() {
            waiting?.cancel()
            source.stop()
            val off = source.hasPermission() && !source.isEnabled()
            trySend(if (off) GpsSight.Off else GpsSight.Unknown)
            val started =
                source.start {
                    waiting?.cancel()
                    source.stop()
                    trySend(GpsSight.Seen)
                }
            if (started) {
                waiting =
                    launch {
                        delay(PATIENCE_MS)
                        trySend(GpsSight.Silent)
                    }
            }
        }

        // Turned on or off from the quick settings, with the app still in front.
        val switched =
            object : BroadcastReceiver() {
                override fun onReceive(
                    context: Context,
                    intent: Intent,
                ) = look()
            }
        val filter = IntentFilter(LocationManager.MODE_CHANGED_ACTION)
        ContextCompat.registerReceiver(this@gpsSight, switched, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        look()
        awaitClose {
            unregisterReceiver(switched)
            source.stop()
        }
    }
