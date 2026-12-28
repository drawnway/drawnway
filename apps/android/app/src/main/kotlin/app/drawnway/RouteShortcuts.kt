package app.drawnway

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat

internal const val ROUTE_SHORTCUT = "route-"

/** Puts saved routes on the home screen of the phone. A tap on one opens it ready to start. */
internal class RouteShortcuts(
    private val context: Context,
) {
    /** Not every home screen takes them. */
    val supported: Boolean get() = ShortcutManagerCompat.isRequestPinShortcutSupported(context)

    /** The home screen asks the driver before it adds it. */
    fun add(route: SavedRoute) {
        val shortcut = shortcut(route.id, labelOf(route.title))
        // One left greyed by a route that was deleted and is back is refused until it is enabled.
        ShortcutManagerCompat.enableShortcuts(context, listOf(shortcut))
        ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
    }

    /** A shortcut cannot be taken off the home screen by the app: it stays there greyed, and says why. */
    fun routeDeleted(id: String) {
        ShortcutManagerCompat.disableShortcuts(context, listOf(ROUTE_SHORTCUT + id), context.getString(R.string.shortcut_gone))
    }

    /** Deletes the saved routes but the one open, and greys the shortcuts to them. */
    fun deleteAll(session: DriveSession) {
        for (id in session.state.value.routesToDelete()) {
            session.deleteRoute(id)
            routeDeleted(id)
        }
    }

    /** Gives the shortcuts the names the routes have now, and brings back those whose route is back. */
    fun follow(saved: List<SavedRoute>) {
        val shortcuts =
            ShortcutManagerCompat
                .getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_PINNED)
                .filter { it.id.startsWith(ROUTE_SHORTCUT) }
        val back = saved.filter { route -> shortcuts.any { !it.isEnabled && it.id == ROUTE_SHORTCUT + route.id } }
        if (back.isNotEmpty()) ShortcutManagerCompat.enableShortcuts(context, back.map { shortcut(it.id, labelOf(it.title)) })
        // Those just brought back too: enabling one does not give it the new name.
        val pinned = shortcuts.associate { it.id.removePrefix(ROUTE_SHORTCUT) to it.shortLabel.toString() }
        val renamed = renamedShortcuts(pinned, saved, ::labelOf)
        if (renamed.isNotEmpty()) ShortcutManagerCompat.updateShortcuts(context, renamed.map { (id, label) -> shortcut(id, label) })
    }

    private fun labelOf(name: String?): String = name ?: context.getString(R.string.unnamed_route)

    private fun shortcut(
        id: String,
        label: String,
    ) = ShortcutInfoCompat
        .Builder(context, ROUTE_SHORTCUT + id)
        .setShortLabel(label)
        .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
        .setIntent(routeOpening(context, id).setAction(Intent.ACTION_VIEW))
        .build()
}

/** The [pinned] shortcuts, by route, whose label is no longer the name of their route, with the new one. */
internal fun renamedShortcuts(
    pinned: Map<String, String>,
    saved: List<SavedRoute>,
    labelOf: (String?) -> String,
): Map<String, String> =
    saved
        .filter { route -> pinned[route.id]?.let { it != labelOf(route.title) } == true }
        .associate { it.id to labelOf(it.title) }
