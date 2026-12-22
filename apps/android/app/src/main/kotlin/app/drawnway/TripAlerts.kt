package app.drawnway

import android.content.Context
import app.drawnway.core.CoreEvent
import app.drawnway.nav.Buzz
import app.drawnway.nav.SpeedTone

private val FELT =
    setOf(
        CoreEvent.LEFT_ROUTE,
        CoreEvent.WRONG_WAY,
        CoreEvent.ARRIVED,
        CoreEvent.CAMERA_AHEAD,
        CoreEvent.ZONE_ENTERED,
    )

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
        val felt = events.any { it in FELT }
        if (felt && preferences.vibrate) buzz.play()
    }

    override fun close() = speedTone.close()
}
