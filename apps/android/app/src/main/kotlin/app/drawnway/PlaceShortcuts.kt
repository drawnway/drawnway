package app.drawnway

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.net.toUri
import app.drawnway.ui.label

private const val TAG = "PlaceShortcuts"

/**
 * Puts home and work on the icon of the app: a long press on it, then one tap, and the trip is
 * ready. Each one opens the app with the request for guidance any other app would send.
 */
internal fun publishPlaceShortcuts(
    context: Context,
    marked: List<Pair<PlaceMark, PlacePin>>,
) {
    val shortcuts =
        marked.map { (mark, place) ->
            val open = Intent(Intent.ACTION_VIEW, guidanceAddress(place.point).toUri(), context, MainActivity::class.java)
            ShortcutInfoCompat
                .Builder(context, mark.key)
                .setShortLabel(context.getString(mark.label()))
                .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
                .setIntent(open)
                .build()
        }
    try {
        ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
    } catch (locked: IllegalStateException) {
        // Before the first unlock after a restart the launcher takes none. The next change sets them.
        Log.w(TAG, "The shortcuts to home and work were not set", locked)
    }
}

/** Tells the launcher that home or work was gone to, so it can offer the one used most. */
internal fun reportPlaceShortcutUsed(
    context: Context,
    mark: PlaceMark,
) {
    ShortcutManagerCompat.reportShortcutUsed(context, mark.key)
}
