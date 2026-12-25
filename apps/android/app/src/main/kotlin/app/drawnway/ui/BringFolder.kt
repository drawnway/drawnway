package app.drawnway.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.drawnway.PickedFolder
import app.drawnway.R
import app.drawnway.RouteToolActions

/** The row that brings in every file of a folder, and asks where in the list they go. */
@Composable
internal fun BringFolderButton(tools: RouteToolActions) {
    var tree by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { picked -> tree = picked?.toString() }
    TextButton(onClick = { picker.launch(null) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(R.string.bring_folder))
    }
    tree?.let { chosen -> FolderPicked(tools, chosen) { tree = null } }
}

/** Lists the folder picked and asks where its files go. */
@Composable
private fun FolderPicked(
    tools: RouteToolActions,
    chosen: String,
    done: () -> Unit,
) {
    var listed by remember(chosen) { mutableStateOf<PickedFolder?>(null) }
    var failed by remember(chosen) { mutableStateOf(false) }
    LaunchedEffect(chosen) {
        val folder = tools.folder(chosen.toUri())
        listed = folder
        failed = folder == null
    }
    if (failed) {
        FolderNote(stringResource(R.string.bring_folder_unread), done)
        return
    }
    val folder = listed ?: return
    val bring = { into: String? ->
        done()
        tools.bring(folder.files, into)
    }
    val name = folder.name
    when {
        folder.files.isEmpty() -> FolderNote(stringResource(R.string.bring_folder_empty), done)
        name == null -> LaunchedEffect(folder) { bring(null) }
        else -> FolderOffer(name, onBring = bring, onDismiss = done)
    }
}

@Composable
private fun FolderOffer(
    name: String,
    onBring: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.bring_folder)) },
        text = {
            Column {
                MenuRow(stringResource(R.string.bring_into_folder, name)) { onBring(name) }
                MenuRow(stringResource(R.string.bring_into_list)) { onBring(null) }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun FolderNote(
    text: String,
    onSeen: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onSeen,
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onSeen) { Text(stringResource(R.string.close)) } },
    )
}
