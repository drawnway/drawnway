package app.drawnway.nav

import android.content.Context
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log

private const val TAG = "Buzz"
private const val BUZZ_MS = 400L

/** One short vibration, for what the driver should notice without looking: off the route, arrived. */
internal class Buzz(
    context: Context,
) {
    private val vibrator = context.getSystemService(Vibrator::class.java)

    fun play() {
        val motor = vibrator?.takeIf { it.hasVibrator() } ?: return
        try {
            motor.vibrate(VibrationEffect.createOneShot(BUZZ_MS, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (e: SecurityException) {
            // A device policy can take the permission away. Guidance goes on without it.
            Log.w(TAG, "The vibration was refused (${e.javaClass.simpleName})")
        }
    }
}
