package app.drawnway

import android.content.Context
import app.drawnway.core.CoreEvent
import app.drawnway.nav.Buzz
import app.drawnway.nav.SpeedTone

/** The sound and the vibration for what the driver should notice without looking. Used from one thread. */
internal class TripAlerts(
    context: Context,
) : AutoCloseable {
    private val speedTone = SpeedTone()
    private val buzz = Buzz(context)

    fun play(
        events: List<CoreEvent>,
        preferences: Preferences,
    ) {
        // Mute means no sound from the app at all. The speed still turns red.
        if (CoreEvent.SPEEDING in events && preferences.speedSound && !preferences.muted) speedTone.play()
        val felt = events.any { it == CoreEvent.LEFT_ROUTE || it == CoreEvent.WRONG_WAY || it == CoreEvent.ARRIVED }
        if (felt && preferences.vibrate) buzz.play()
    }

    override fun close() = speedTone.close()
}
