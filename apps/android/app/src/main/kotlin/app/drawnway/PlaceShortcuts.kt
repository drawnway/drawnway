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
    /** The context the words come from: the language chosen in the app, not that of the device. */
    labels: Context,
    marked: List<Pair<PlaceMark, PlacePin>>,
) {
    val shortcuts =
        marked.map { (mark, place) ->
            val open = Intent(Intent.ACTION_VIEW, guidanceAddress(place.point).toUri(), context, MainActivity::class.java)
            ShortcutInfoCompat
                .Builder(context, mark.key)
                .setShortLabel(labels.getString(mark.label()))
                .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
                .setIntent(open)
                .build()
        }
    // A shortcut the driver pinned to the home screen outlives the list here. One whose mark
    // was taken away is switched off, or it would go on leading to the old place.
    val unmarked = PlaceMark.entries.filter { mark -> marked.none { it.first == mark } }.map(PlaceMark::key)
    try {
        ShortcutManagerCompat.enableShortcuts(context, shortcuts)
        ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
        if (unmarked.isNotEmpty()) {
            ShortcutManagerCompat.disableShortcuts(context, unmarked, labels.getString(R.string.place_shortcut_gone))
        }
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
