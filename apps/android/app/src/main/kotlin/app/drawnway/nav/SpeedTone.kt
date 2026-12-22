package app.drawnway.nav

import android.media.AudioManager
import android.media.ToneGenerator
import android.util.Log

private const val TAG = "SpeedTone"
private const val VOLUME = 85
private const val TONE_MS = 350

/** The short sound that says the speed went over the limit. Used from one thread. */
internal class SpeedTone : AutoCloseable {
    private var generator: ToneGenerator? = null

    // The generator reports any failure, such as no free audio track, as a bare RuntimeException.
    // A warning that cannot sound must never end the trip.
    @Suppress("TooGenericExceptionCaught")
    fun play() {
        try {
            val ready = generator ?: ToneGenerator(AudioManager.STREAM_MUSIC, VOLUME).also { generator = it }
            ready.startTone(ToneGenerator.TONE_PROP_BEEP2, TONE_MS)
        } catch (e: RuntimeException) {
            Log.w(TAG, "The speed warning could not sound (${e.javaClass.simpleName})")
        }
    }

    override fun close() {
        generator?.release()
        generator = null
    }
}
