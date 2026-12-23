package app.drawnway.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.drawnway.AppBuild
import app.drawnway.BuildConfig
import app.drawnway.Phone
import app.drawnway.R
import app.drawnway.bugReportText
import app.drawnway.bugReportUrl

internal val THIS_BUILD = AppBuild(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, BuildConfig.GIT_COMMIT)

/** Puts [text] on the clipboard, saying so where the system does not. */
internal fun Context.copy(text: String) {
    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(getString(R.string.app_name), text))
    // From Android 13 the system shows what was copied by itself.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(this, R.string.version_copied, Toast.LENGTH_SHORT).show()
    }
}

/** Opens [url] in the browser. A phone without one keeps the address on screen instead. */
internal fun UriHandler.openOrSay(
    url: String,
    context: Context,
) {
    try {
        openUri(url)
    } catch (_: IllegalArgumentException) {
        Toast.makeText(context, url, Toast.LENGTH_LONG).show()
    }
}

/** Shows what would be filled in, before the public form is opened or the text copied. */
@Composable
internal fun BugReportDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val links = LocalUriHandler.current
    val phone = Phone(Build.VERSION.RELEASE, Build.MANUFACTURER, Build.MODEL)
    val text = bugReportText(THIS_BUILD, phone)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.bug_report)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.bug_report_intro))
                SelectionContainer { Text(text, style = MaterialTheme.typography.bodyMedium) }
                TextButton(onClick = { links.openOrSay(bugReportUrl(THIS_BUILD, phone), context) }) {
                    Text(stringResource(R.string.bug_report_open))
                }
                TextButton(onClick = { context.copy(text) }) { Text(stringResource(R.string.bug_report_copy)) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}
