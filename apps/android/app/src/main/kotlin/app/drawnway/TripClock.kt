package app.drawnway

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import java.time.Instant
import java.time.ZoneId

private const val SECONDS_IN_MINUTE = 60

/** How far the local clock is from UTC at a moment, in minutes. */
internal fun utcOffsetMinutes(
    unixMs: Long,
    zone: ZoneId,
): Short = (zone.rules.getOffset(Instant.ofEpochMilli(unixMs)).totalSeconds / SECONDS_IN_MINUTE).toShort()

/**
 * Gives the date, the time and the offset of the local clock when asked, and by itself when the
 * driver or the network changes the clock or the time zone.
 */
internal class TripClock(
    private val context: Context,
    private val wallClock: () -> Long,
    private val send: (unixMs: Long, utcOffsetMin: Short) -> Unit,
) : AutoCloseable {
    private val changed =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) = tell()
        }

    init {
        val filter =
            IntentFilter().apply {
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            }
        ContextCompat.registerReceiver(context, changed, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun tell() {
        val now = wallClock()
        send(now, utcOffsetMinutes(now, ZoneId.systemDefault()))
    }

    override fun close() {
        context.unregisterReceiver(changed)
    }
}
