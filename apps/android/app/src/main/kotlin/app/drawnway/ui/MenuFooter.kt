package app.drawnway.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.BackupProgress
import app.drawnway.Developer
import app.drawnway.Preferences
import app.drawnway.R
import kotlinx.coroutines.flow.StateFlow

/** The guide over the menu: of the [page] that is open, or of the whole app. */
@Composable
internal fun MenuGuide(
    page: SettingsPage?,
    tour: () -> Unit,
    demo: () -> Unit,
    /** Gets the menu out of the way, so that what the tour opens is seen. */
    onLearn: () -> Unit,
    onOpen: (SettingsPage) -> Unit,
    onDismiss: () -> Unit,
) {
    val wholeScreen = LocalWholeScreen.current
    val ways =
        HowToWays(
            tour = {
                onDismiss()
                wholeScreen {
                    onLearn()
                    tour()
                }
            },
            demo = {
                onDismiss()
                wholeScreen {
                    onLearn()
                    demo()
                }
            },
            open = { chosen ->
                onDismiss()
                onOpen(chosen)
            },
        )
    HowToDialog(page, ways, onDismiss)
}

/** The end of the menu: the backup, and what the app is and does with data. */
@Composable
internal fun MenuFooter(
    actions: MenuActions,
    preferences: Preferences,
) {
    val developer = preferences.developer
    var showAbout by rememberSaveable { mutableStateOf(false) }
    var showPrivacy by rememberSaveable { mutableStateOf(false) }
    var showReport by rememberSaveable { mutableStateOf(false) }
    var showTerms by rememberSaveable { mutableStateOf(false) }
    var showSites by rememberSaveable { mutableStateOf(false) }
    var showBug by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    HorizontalDivider(Modifier.padding(top = 16.dp))
    GroupTitleWithHelp(stringResource(R.string.backup_group), HowTo.Backup)
    WholeScreenRow(stringResource(R.string.backup_save), actions.saveBackup)
    WholeScreenRow(stringResource(R.string.backup_restore), actions.restoreBackup)
    BackupLine(actions.backupProgress)
    CloudBackupRow(actions.cloud)
    FolderCopyRows(actions.folderCopy)
    MenuRow(stringResource(R.string.where_to_draw), onClick = { showSites = true })
    // The menu has no place to report, and the position of the driver must not stand in for one.
    MenuRow(stringResource(R.string.report_problem), onClick = { showReport = true })
    MenuRow(stringResource(R.string.bug_report), onClick = { showBug = true })
    MenuRow(stringResource(R.string.terms_menu), onClick = { showTerms = true })
    MenuRow(stringResource(R.string.privacy), onClick = { showPrivacy = true })
    MenuRow(stringResource(R.string.about), onClick = { showAbout = true })
    if (showAbout) AboutDialog(developer, actions.change, onDismiss = { showAbout = false })
    if (showPrivacy) PrivacyDialog(preferences, actions, onDismiss = { showPrivacy = false })
    if (showReport) ReportHowDialog(onDismiss = { showReport = false })
    if (showTerms) LegalDialog(LegalText.Terms, onDismiss = { showTerms = false })
    if (showSites) WhereToDrawDialog(onDismiss = { showSites = false })
    if (showBug) BugReportDialog(onDismiss = { showBug = false })
    if (developer.on) DeveloperRows(developer, actions)
    // The build, for whoever is asked which one they have.
    MenuRow(stringResource(R.string.about_version, THIS_BUILD.line), onClick = { context.copy(THIS_BUILD.line) })
}

/** How the backup asked for in the rows above it is going, said there: the panel is under the menu. */
@Composable
private fun BackupLine(progress: StateFlow<BackupProgress>) {
    val shown by progress.collectAsStateWithLifecycle()
    Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        when (val now = shown) {
            BackupProgress.None -> {}

            BackupProgress.Busy -> {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp))
            }

            is BackupProgress.Done -> {
                Note(stringResource(noteText(now.note)))
            }

            BackupProgress.Failed -> {
                Note(stringResource(R.string.error_backup), MaterialTheme.colorScheme.error)
            }
        }
    }
}
