package app.drawnway

/** What can be done with the folders of the list. A folder is there while a route is in it. */
class FolderActions(
    /** Puts a route in a folder, a new one or not, or out of any with null. */
    val put: (id: String, folder: String?) -> Unit = { _, _ -> },
    val rename: (folder: String, name: String) -> Unit = { _, _ -> },
    /** Makes the routes of a folder the stages of one journey, in this order of ids. */
    val inStages: (folder: String, ids: List<String>) -> Unit = { _, _ -> },
    val noStages: (folder: String) -> Unit = {},
    val moveStage: (id: String, by: Int) -> Unit = { _, _ -> },
    /** The routes stay in the list, in no folder. */
    val undo: (folder: String) -> Unit = {},
)

/** As [RouteLibrary.arrange]. */
internal fun RouteShelf.arrange(how: List<SavedRoute>.() -> List<SavedRoute>) = change { arrange(how) }

internal fun folderActions(shelf: RouteShelf) =
    FolderActions(
        put = { id, folder -> shelf.arrange { put(id, folder) } },
        rename = { folder, name -> shelf.arrange { folderRenamed(folder, name) } },
        inStages = { folder, ids -> shelf.arrange { inStages(folder, ids) } },
        noStages = { folder -> shelf.arrange { changed(folder) { it.copy(stage = null) } } },
        moveStage = { id, by -> shelf.arrange { stageMoved(id, by) } },
        undo = { folder -> shelf.arrange { changed(folder) { null } } },
    )

private fun List<SavedRoute>.inFolder(name: String) = filter { it.folder?.name == name }

private fun List<SavedRoute>.changed(
    folder: String,
    change: (InFolder) -> InFolder?,
): List<SavedRoute> = map { route -> route.folder?.takeIf { it.name == folder }?.let { route.copy(folder = change(it)) } ?: route }

/** Two names that differ in case alone are one folder. In a journey the route is its last stage. */
internal fun List<SavedRoute>.put(
    id: String,
    folder: String?,
): List<SavedRoute> {
    val asked = folder?.let(::cleanName)
    val name = firstNotNullOfOrNull { route -> route.folder?.name?.takeIf { it.equals(asked, ignoreCase = true) } } ?: asked
    if (any { it.id == id && it.folder?.name == name }) return this
    val last = name?.let { inFolder(it).mapNotNull { route -> route.folder?.stage }.maxOrNull() }
    return map { if (it.id == id) it.copy(folder = name?.let { to -> InFolder(to, last?.plus(1)) }) else it }
}

/** A folder that gets the name of another one goes into it. */
internal fun List<SavedRoute>.folderRenamed(
    folder: String,
    name: String,
): List<SavedRoute> {
    val clean = cleanName(name) ?: return this
    val other = any { route -> route.folder?.name?.let { it != folder && it.equals(clean, ignoreCase = true) } == true }
    if (other) return inFolder(folder).stagesFirst().fold(this) { routes, route -> routes.put(route.id, clean) }
    return changed(folder) { it.copy(name = clean) }
}

internal fun List<SavedRoute>.inStages(
    folder: String,
    ids: List<String>,
): List<SavedRoute> {
    val order = inFolder(folder).sortedBy { route -> ids.indexOf(route.id).takeIf { it >= 0 } ?: ids.size }.map { it.id }
    return map { if (it.folder?.name == folder) it.copy(folder = InFolder(folder, order.indexOf(it.id) + 1)) else it }
}

/** Moves a stage before or after the ones beside it. The first and the last stay where they would leave. */
internal fun List<SavedRoute>.stageMoved(
    id: String,
    by: Int,
): List<SavedRoute> {
    val folder = firstOrNull { it.id == id }?.folder?.takeIf { it.stage != null } ?: return this
    val order = inFolder(folder.name).stagesFirst().map { it.id }.toMutableList()
    val from = order.indexOf(id)
    order.add((from + by).coerceIn(order.indices), order.removeAt(from))
    return inStages(folder.name, order)
}

/** The stage after a route in its journey, or null at its end and for a route of none. */
internal fun List<SavedRoute>.nextStage(id: String): SavedRoute? {
    val folder = firstOrNull { it.id == id }?.folder
    val stage = folder?.stage ?: return null
    return inFolder(folder.name)
        .filter {
            it.folder?.stage?.let { other ->
                other > stage
            } == true
        }.minByOrNull { it.folder?.stage ?: stage }
}

/** The stage to offer at the arrival. A route driven from its end to its start goes the other way. */
internal fun UiState.nextStage(): SavedRoute? = route?.takeUnless { it.reversed }?.id?.let(saved::nextStage)

internal fun List<SavedRoute>.stagesFirst() = sortedBy { it.folder?.stage ?: Int.MAX_VALUE }
