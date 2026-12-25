package app.drawnway

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

private const val EXTRA_QUICK = "app.drawnway.extra.QUICK_START"

/** What a tile of the quick settings opens the app ready for. */
internal enum class QuickStart { Record, Drive }

internal fun quickStartOf(intent: Intent?): QuickStart? {
    // Opened again from the recent apps, the system sends the old intent once more.
    if (intent == null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
    val asked = intent.getStringExtra(EXTRA_QUICK)
    return QuickStart.entries.firstOrNull { it.name == asked }
}

/**
 * A tile that opens the app at one way to drive. It starts nothing: the driver does, in the app.
 * Its label is fixed, so a locked screen shows nothing of the driver's.
 */
abstract class QuickStartTile internal constructor(
    private val what: QuickStart,
) : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) unlockAndRun { open() } else open()
    }

    // The older call is the only one before Android 14.
    @SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun open() {
        val intent =
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(EXTRA_QUICK, what.name)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            startActivityAndCollapse(PendingIntent.getActivity(this, what.ordinal, intent, flags))
        } else {
            startActivityAndCollapse(intent)
        }
    }
}

/** "Record a route". */
class RecordTile : QuickStartTile(QuickStart.Record)

/** "Just drive". */
class DriveTile : QuickStartTile(QuickStart.Drive)
