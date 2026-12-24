package app.drawnway.nav

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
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

    /** Positions come, all too vague for a trip to use. */
    Weak,

    Seen,
}

/**
 * What a position says, or null for nothing yet. The first ones are often vague and get better in
 * a moment, so a weak signal is told only once the driver has [waited].
 */
internal fun sightOf(
    usable: Boolean,
    waited: Boolean,
): GpsSight? =
    when {
        usable -> GpsSight.Seen
        waited -> GpsSight.Weak
        else -> null
    }

/** Tells what the positions say while the first one a trip could use is waited for. */
internal class FirstSight(
    private val scope: CoroutineScope,
    private val tell: (GpsSight) -> Unit,
) {
    private var patience: Job? = null
    private var quiet: Job? = null
    private var vague = false
    private var waited = false

    fun begin() {
        end()
        vague = false
        waited = false
        patience =
            scope.launch {
                delay(PATIENCE_MS)
                waited = true
                tell(if (vague) GpsSight.Weak else GpsSight.Silent)
            }
    }

    fun heard(usable: Boolean) {
        quiet?.cancel()
        vague = !usable
        if (usable) {
            patience?.cancel()
        } else {
            quiet =
                scope.launch {
                    // The vague ones stopped coming too: the signal is gone and no longer weak.
                    delay(PATIENCE_MS)
                    vague = false
                    if (waited) tell(GpsSight.Silent)
                }
        }
        sightOf(usable, waited)?.let(tell)
    }

    fun end() {
        patience?.cancel()
        quiet?.cancel()
    }
}

/**
 * Looks for the first position a trip could use while collected, on the main thread, and then lets the GPS rest.
 * It also wakes the receiver up, so that a trip started right after finds it ready.
 */
internal fun Context.gpsSight(): Flow<GpsSight> =
    callbackFlow {
        val source = LocationSource(this@gpsSight)
        val first = FirstSight(this) { trySend(it) }

        fun look() {
            first.end()
            source.stop()
            val off = source.hasPermission() && !source.isEnabled()
            trySend(if (off) GpsSight.Off else GpsSight.Unknown)
            val started =
                source.start { location ->
                    val usable = location.isUsable()
                    if (usable) source.stop()
                    first.heard(usable)
                }
            if (started) first.begin()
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
