package app.drawnway.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.drawnway.ListRow
import app.drawnway.PreferenceStore
import app.drawnway.R
import app.drawnway.RouteMap
import app.drawnway.RouteOrder
import app.drawnway.SavedRoute
import app.drawnway.inOrder
import app.drawnway.listRows
import app.drawnway.named
import java.text.Collator

private val LIST_MAX_HEIGHT = 264.dp

/** The share of the window the list may take, so the map stays on screen when it is short. */
private const val LIST_WINDOW_SHARE = 0.3f
private val ROW_MIN_HEIGHT = 64.dp
private val TARGET = 48.dp
private val SKETCH_SIZE = 44.dp
private val FOLDER_INSET = 16.dp
private val SKETCH_STROKE = 2.5.dp

/** What the user asked to do with one saved route, waiting for a dialog to confirm it. */
private enum class Pending { Rename, Delete, Link, Folder }

/** With fewer routes than this the list needs no search. */
private const val SEARCH_FROM = 6
private const val QUERY_MAX = 60

@Composable
private fun RouteSearch(
    query: String,
    found: Boolean,
    onQuery: (String) -> Unit,
) {
    OutlinedTextField(
        value = query,
        onValueChange = { onQuery(it.take(QUERY_MAX)) },
        label = { Text(stringResource(R.string.search_routes)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
    )
    if (!found) {
        Text(
            stringResource(R.string.search_none),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 8.dp),
        )
    }
}

/** The routes kept in the app. A tap opens one; its menu renames or deletes it. */
@Composable
internal fun SavedRoutes(
    routes: List<SavedRoute>,
    actions: LibraryActions,
    offline: Map<String, RouteMap>,
    order: RouteOrder,
    onOrder: (RouteOrder) -> Unit,
    modifier: Modifier = Modifier,
) {
    val locale = LocalResources.current.configuration.locales[0]
    val context = LocalContext.current
    val store = remember(context) { PreferenceStore(context) }
    var query by rememberSaveable { mutableStateOf("") }
    // A short list is read at a glance: the search shows up when there is something to search.
    val searchable = routes.size >= SEARCH_FROM
    val shown =
        remember(routes, order, locale, query, searchable) {
            routes.named(if (searchable) query else "").inOrder(order, Collator.getInstance(locale))
        }
    var openFolders by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val rows =
        remember(shown, openFolders, locale) {
            listRows(shown, openFolders, searching = searchable && query.isNotBlank(), byName = Collator.getInstance(locale))
        }
    // Saved by id, so a dialog survives a rotation and closes by itself when the route is gone.
    var pendingId by rememberSaveable { mutableStateOf<String?>(null) }
    var pending by rememberSaveable { mutableStateOf<Pending?>(null) }
    val ask = { id: String, what: Pending ->
        pendingId = id
        pending = what
    }
    val dismiss = { pending = null }

    Column(modifier) {
        ListHeader(order, onOrder)
        if (searchable) RouteSearch(query, found = shown.isNotEmpty()) { query = it }
        val windowPixels = LocalWindowInfo.current.containerSize.height
        val windowHeight = with(LocalDensity.current) { windowPixels.toDp() }
        // Beside the map the panel has the whole height: the list takes what the buttons leave.
        val most = if (LocalPanelBeside.current) windowHeight else minOf(LIST_MAX_HEIGHT, windowHeight * LIST_WINDOW_SHARE)
        val list = rememberLazyListState()
        ShowFilledFolder(list, routes, rows)
        LazyColumn(Modifier.heightIn(max = most), list) {
            items(rows, key = ListRow::key) { row ->
                when (row) {
                    is ListRow.Folder -> {
                        FolderRow(row, actions.folders) { if (row.open) openFolders -= row.name else openFolders += row.name }
                    }

                    is ListRow.Route -> {
                        val route = row.route
                        SavedRouteRow(route, offline[route.id], { actions.open(route.id) }, rowMenu(route, actions, store, ask))
                    }
                }
            }
        }
    }

    val target = routes.firstOrNull { it.id == pendingId } ?: return
    val linked = {
        store.linkNoteSeen = true
        actions.shareLink(target.id)
    }
    PendingDialog(pending, target, routes, actions, dismiss, linked)
}

/** The dialog that confirms what was asked of [target], if anything was. */
@Composable
private fun PendingDialog(
    pending: Pending?,
    target: SavedRoute,
    routes: List<SavedRoute>,
    actions: LibraryActions,
    dismiss: () -> Unit,
    shareLink: () -> Unit,
) {
    when (pending) {
        Pending.Rename -> {
            NameDialog(stringResource(R.string.rename_route), target.name.orEmpty(), onDismiss = dismiss) { name ->
                dismiss()
                actions.rename(target.id, name)
            }
        }

        Pending.Delete -> {
            DeleteDialog(target.name ?: stringResource(R.string.unnamed_route), onDismiss = dismiss) {
                dismiss()
                actions.delete(target.id)
            }
        }

        Pending.Link -> {
            LinkNoteDialog(onDismiss = dismiss) {
                dismiss()
                shareLink()
            }
        }

        Pending.Folder -> {
            FolderDialog(target, routes, dismiss) { folder ->
                dismiss()
                actions.folders.put(target.id, folder)
            }
        }

        null -> {}
    }
}

private fun rowMenu(
    route: SavedRoute,
    actions: LibraryActions,
    store: PreferenceStore,
    ask: (String, Pending) -> Unit,
) = RowMenu(
    reverse = { actions.openReversed(route.id) },
    keepOffline = { actions.keepOffline(route.id) },
    share = { actions.share(route.id) },
    shareGpx = { actions.shareGpx(route.id) },
    change = { actions.change(route.id) },
    wayTo = { actions.wayTo(route.id) },
    shareCode = { actions.shareCode(route.id) },
    shareLink = { if (store.linkNoteSeen) actions.shareLink(route.id) else ask(route.id, Pending.Link) },
    pin = actions.pin?.let { pin -> { pin(route.id) } },
    folder = { ask(route.id, Pending.Folder) },
    moveStage = route.folder?.stage?.let { { by: Int -> actions.folders.moveStage(route.id, by) } },
    rename = { ask(route.id, Pending.Rename) },
    delete = { ask(route.id, Pending.Delete) },
)

/** What the menu of one row can do. */
private class RowMenu(
    val reverse: () -> Unit,
    val keepOffline: () -> Unit,
    val share: () -> Unit,
    val shareGpx: () -> Unit,
    val shareLink: () -> Unit,
    val shareCode: () -> Unit,
    val change: () -> Unit,
    val wayTo: () -> Unit,
    val pin: (() -> Unit)?,
    val folder: () -> Unit,
    /** Null for a route that is no stage. */
    val moveStage: ((Int) -> Unit)?,
    val rename: () -> Unit,
    val delete: () -> Unit,
)

@Composable
private fun SavedRouteRow(
    route: SavedRoute,
    map: RouteMap?,
    onOpen: () -> Unit,
    menu: RowMenu,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = ROW_MIN_HEIGHT)
                .clickable(role = Role.Button, onClick = onOpen)
                .padding(start = if (route.folder == null) 0.dp else FOLDER_INSET),
    ) {
        RouteSketch(route.shape, Modifier.padding(end = 12.dp).size(SKETCH_SIZE))
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            val name = route.name ?: stringResource(R.string.unnamed_route)
            Text(
                route.folder?.stage?.let { "$it. $name" } ?: name,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                routeFacts(route) + routeMapMark(map),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        RouteMenu(route.name ?: stringResource(R.string.unnamed_route), menu)
    }
}

/** What tells one route from another before it is opened: how far, how long, and what is on the way. */
@Composable
private fun routeFacts(route: SavedRoute): String =
    listOfNotNull(
        rememberDistanceText(route.lengthMeters),
        route.seconds?.let { rememberDurationText(it) },
        if (route.stops > 0) pluralStringResource(R.plurals.stops_on_way, route.stops, route.stops) else null,
        pluralStringResource(R.plurals.turns, route.turns, route.turns),
    ).joinToString(" · ")

@Composable
private fun RouteMenu(
    routeName: String,
    menu: RowMenu,
) {
    var open by remember { mutableStateOf(false) }
    val label = stringResource(R.string.route_options, routeName)
    Box {
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                Modifier
                    .sizeIn(minWidth = TARGET, minHeight = TARGET)
                    .clickable(role = Role.Button) { open = true }
                    .semantics { contentDescription = label },
        ) {
            Text("⋮", fontSize = 22.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            val items =
                listOfNotNull(
                    R.string.drive_reversed to menu.reverse,
                    R.string.offline_keep_route to menu.keepOffline,
                    R.string.share to menu.share,
                    R.string.share_gpx to menu.shareGpx,
                    R.string.share_link to menu.shareLink,
                    R.string.share_qr to menu.shareCode,
                    R.string.plan_change to menu.change,
                    R.string.join_route to menu.wayTo,
                    menu.pin?.let { R.string.shortcut_add to it },
                    R.string.folder_put to menu.folder,
                    menu.moveStage?.let { move -> R.string.stage_earlier to { move(-1) } },
                    menu.moveStage?.let { move -> R.string.stage_later to { move(1) } },
                    R.string.rename to menu.rename,
                    R.string.delete to menu.delete,
                )
            for ((label, action) in items) {
                DropdownMenuItem(
                    text = { Text(stringResource(label)) },
                    onClick = {
                        open = false
                        action()
                    },
                )
            }
        }
    }
}

/** The title of the list and the order it is in. A tap on the order changes it. */
@Composable
private fun ListHeader(
    order: RouteOrder,
    onOrder: (RouteOrder) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.your_routes),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Box {
            TextButton(onClick = { open = true }, modifier = Modifier.heightIn(min = TARGET)) {
                Text(stringResource(order.label))
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                for (choice in RouteOrder.entries) {
                    DropdownMenuItem(
                        text = { Text(stringResource(choice.label)) },
                        onClick = {
                            open = false
                            onOrder(choice)
                        },
                    )
                }
            }
        }
    }
}

/** The line of a route as a small drawing. A route with no drawing leaves the space empty. */
@Composable
internal fun RouteSketch(
    shape: List<Float>,
    modifier: Modifier = Modifier,
) {
    val color = routeColor()
    Canvas(modifier) {
        if (shape.size < 2 * 2) return@Canvas
        val inset = SKETCH_STROKE.toPx()
        val side = size.minDimension - 2 * inset
        val path = Path()
        for (index in shape.indices step 2) {
            val x = inset + shape[index] * side
            val y = inset + shape[index + 1] * side
            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color, style = Stroke(width = inset, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** Asks for one line of text, a name. */
@Composable
internal fun NameDialog(
    title: String,
    current: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    // The whole name starts selected, so typing replaces it and one tap keeps it.
    var name by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(current, TextRange(0, current.length)))
    }
    val focus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            // Inside the dialog, so the field is on screen when it is asked to take the focus.
            LaunchedEffect(Unit) { focus.requestFocus() }
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                modifier = Modifier.focusRequester(focus),
            )
        },
        confirmButton = { TextButton(onClick = { onSave(name.text) }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun DeleteDialog(
    name: String,
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.delete_route)) },
        text = { Text(stringResource(R.string.delete_route_body, name)) },
        confirmButton = { TextButton(onClick = onDelete) { Text(stringResource(R.string.delete)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
