package app.drawnway

/** One line of the list on screen. */
internal sealed interface ListRow {
    val key: String

    data class Folder(
        val name: String,
        /** In the order they are shown. */
        val routes: List<SavedRoute>,
        val open: Boolean,
    ) : ListRow {
        override val key get() = "folder $name"
        val inStages get() = routes.any { it.folder?.stage != null }
    }

    data class Route(
        val route: SavedRoute,
    ) : ListRow {
        override val key get() = route.id
    }
}

/**
 * The folders by name, those in [open] followed by their routes, then the routes in none. The
 * routes keep the order they come in, but for stages. While searching, the routes found alone.
 */
internal fun listRows(
    routes: List<SavedRoute>,
    open: Collection<String>,
    searching: Boolean,
    byName: Comparator<in String>,
): List<ListRow> {
    if (searching) return routes.map(ListRow::Route)
    val folders = routes.filter { it.folder != null }.groupBy { it.folder?.name.orEmpty() }
    return buildList {
        for (name in folders.keys.sortedWith(byName)) {
            val inside = folders.getValue(name).stagesFirst()
            add(ListRow.Folder(name, inside, name in open))
            if (name in open) inside.mapTo(this, ListRow::Route)
        }
        routes.filter { it.folder == null }.mapTo(this, ListRow::Route)
    }
}

/** What tells a route just kept, or just put in a folder, from one that was there. */
internal data class KeptAt(
    val folder: String?,
    val millis: Long,
)

internal fun List<SavedRoute>.keptAt(): Map<String, KeptAt> = associate { it.id to KeptAt(it.folder?.name, it.addedAtMillis) }

/**
 * The first row of a route kept since [before], or put in another folder since. That of its folder
 * while closed. Null when there is none, and for the first routes read, which are not new.
 */
internal fun List<ListRow>.firstNew(before: Map<String, KeptAt>): Int? {
    if (before.isEmpty()) return null
    val isNew = { route: SavedRoute ->
        val was = before[route.id]
        was == null || route.addedAtMillis > was.millis || (route.folder != null && route.folder.name != was.folder)
    }
    return indexOfFirst { row ->
        when (row) {
            is ListRow.Folder -> !row.open && row.routes.any(isNew)
            is ListRow.Route -> isNew(row.route)
        }
    }.takeIf { it >= 0 }
}
