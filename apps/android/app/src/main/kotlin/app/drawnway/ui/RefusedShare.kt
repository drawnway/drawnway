package app.drawnway.ui

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.drawnway.R
import app.drawnway.RefusedListEditor
import app.drawnway.RefusedPicking
import app.drawnway.core.RefusedEntry
import app.drawnway.kind
import app.drawnway.readRefusedList
import app.drawnway.sharedFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

/** The list as a file: given to someone, or taken from one. */
@Composable
internal fun ShareRow(
    editor: RefusedListEditor,
    canShare: Boolean,
) {
    val scope = rememberCoroutineScope()
    val resolver = LocalContext.current.contentResolver
    val open =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) scope.launch { editor.sharing.offer(resolver.readRefusedList(uri, Dispatchers.IO)) }
        }
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.Center) {
        // Any type: what a chat app calls a file it passes on is not to be trusted.
        TextButton(onClick = { open.launch(arrayOf("*/*")) }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.refused_share_open))
        }
        if (canShare) {
            TextButton(onClick = editor.sharing::share, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.refused_share_send))
            }
        }
    }
}

/** What goes out, or came in, each to be left out before anything is done with it. */
@Composable
internal fun RefusedPickScreen(
    editor: RefusedListEditor,
    picking: RefusedPicking,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize()) {
        RefusedBar(stringResource(if (picking.sharing) R.string.refused_share_send else R.string.refused_share_look), editor::back)
        LazyColumn(Modifier.weight(1f).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
            itemsIndexed(picking.entries) { index, entry ->
                PickRow(entry, picking.entries, index in picking.picked) { editor.sharing.pick(picking, index) }
            }
        }
        Button(
            onClick = {
                if (picking.sharing) scope.launch { context.send(picking.chosen) } else editor.sharing.add(picking)
            },
            enabled = picking.picked.isNotEmpty(),
            modifier =
                Modifier
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 12.dp)
                    .heightIn(min = 56.dp),
        ) { Text(stringResource(if (picking.sharing) R.string.share else R.string.refused_share_add)) }
    }
}

@Composable
private fun PickRow(
    entry: RefusedEntry,
    all: List<RefusedEntry>,
    picked: Boolean,
    onPick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .toggleable(value = picked, role = Role.Checkbox) { onPick() }
                .heightIn(min = 56.dp)
                .padding(horizontal = 24.dp, vertical = 8.dp),
    ) {
        Checkbox(checked = picked, onCheckedChange = null)
        Column {
            Text(shownName(entry, all.filter { it.place.kind() == entry.place.kind() }), style = MaterialTheme.typography.bodyLarge)
            if (entry.hours != null) Text(hoursText(entry.hours), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private suspend fun Context.send(entries: List<RefusedEntry>) {
    val file: File = entries.sharedFile(cacheDir, Dispatchers.IO) ?: return
    val send =
        Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(this, "$packageName.files", file))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    startActivity(Intent.createChooser(send, getString(R.string.share)))
}
