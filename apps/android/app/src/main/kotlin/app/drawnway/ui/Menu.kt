package app.drawnway.ui

import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DrawerDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.drawnway.AppLanguage
import app.drawnway.BackupProgress
import app.drawnway.CloudActions
import app.drawnway.FolderCopyActions
import app.drawnway.OfflineArea
import app.drawnway.OwnAlertActions
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.RecordingActions
import app.drawnway.TalkLevel
import app.drawnway.TrackerActions
import app.drawnway.TrackerState
import app.drawnway.TripEntry
import app.drawnway.UnitSystem
import app.drawnway.VehicleColor
import app.drawnway.VehicleShape
import app.drawnway.VoiceOutput
import app.drawnway.VoiceVolume
import app.drawnway.core.MapArea
import app.drawnway.nav.VoiceOption
import kotlinx.coroutines.flow.StateFlow

private val AVATAR = 64.dp

/** What the menu can change. One value, so the screen passes it down whole. */
class MenuActions(
    /** The language is apart from the rest: the screen is rebuilt when it changes. */
    val chooseLanguage: (AppLanguage?) -> Unit,
    val change: ((Preferences) -> Preferences) -> Unit,
    val installVoice: () -> Unit,
    /** The voices of the language spoken now. Asks the speech engine, so it is called off the main thread. */
    val voices: suspend () -> List<VoiceOption>,
    /** Says a line in the voice picked. */
    val sampleVoice: (String) -> Unit,
    /** Asks where to save a backup of the choices and the routes. */
    val saveBackup: () -> Unit,
    /** Asks for a backup to bring back. */
    val restoreBackup: () -> Unit,
    val backupProgress: StateFlow<BackupProgress>,
    val clearTrips: () -> Unit,
    /** Forgets the trip that ended at a time. */
    val removeTrip: (Long) -> Unit,
    /** Deletes the saved routes, but not the one open. */
    val clearRoutes: () -> Unit,
    /** Wipes the places gone to lately. */
    val clearRecent: () -> Unit,
    /** Wipes the turns missed on earlier trips. */
    val forgetMissed: () -> Unit,
    /** Wipes the trips learned. */
    val forgetLearned: () -> Unit,
    /** Hands the trip history, as a table, to the app the driver picks. */
    val exportTrips: () -> Unit,
    /** Writes the trip history, as a table, to the file the driver picked. */
    val saveTrips: (Uri) -> Unit,
    val planned: PlannedActions,
    /** Shows the tour of the app again. */
    val learn: () -> Unit,
    /** Drives a route that comes with the app, with no need to leave the place. */
    val demo: () -> Unit,
    val offline: OfflineActions,
    /** The map reports the part it shows, so that part can be downloaded. */
    val mapMoved: (MapArea) -> Unit,
    val tracker: TrackerActions,
    val recording: RecordingActions,
    val cloud: CloudActions,
    val folderCopy: FolderCopyActions,
    val voicePacks: VoicePackActions,
    val ownAlerts: OwnAlertActions = OwnAlertActions(),
)

/** What the menu lists besides the choices. */
internal class MenuLists(
    val trips: List<TripEntry>,
    val maps: List<OfflineArea>,
    val hasRoute: Boolean,
    val tracker: TrackerState,
    val hasMissedTurns: Boolean,
    val hasLearnedTrips: Boolean,
    val part: PartNews,
)

/**
 * The side menu: who is driving, then every choice the app has, then what the app is.
 *
 * Everything shown here is kept on this device. There is no account behind the profile.
 */
@Composable
internal fun Menu(
    preferences: Preferences,
    units: UnitSystem,
    actions: MenuActions,
    lists: MenuLists,
    modifier: Modifier = Modifier,
    /** Called when the tour was asked for, so the menu can get out of its way. */
    onLearn: () -> Unit = {},
) {
    var renaming by rememberSaveable { mutableStateOf(false) }
    var open by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var soughtName by rememberSaveable { mutableStateOf<Int?>(null) }
    val sought = remember(soughtName) { SETTINGS.firstOrNull { it.name == soughtName } }
    val openPage = { chosen: SettingsPage? ->
        soughtName = null
        open = chosen
    }
    var guided by rememberSaveable { mutableStateOf(false) }
    val change = actions.change
    val page = open
    BackHandler(enabled = page != null || query.isNotEmpty()) { if (page != null) openPage(null) else query = "" }
    // The dark top of each page reaches the edge of the window, under the clock, and stays there.
    ModalDrawerSheet(modifier, windowInsets = WindowInsets(0)) {
        // Each page starts at its top: where the list was scrolled to says nothing about it.
        PageSlide(page, { if (it == null) 0 else 1 }, Modifier.fillMaxSize(), color = DrawerDefaults.modalContainerColor) { shown ->
            CompositionLocalProvider(LocalSought provides sought) {
                if (shown != null) {
                    Column {
                        SettingsTitle(shown, onHow = { guided = true }, onBack = { openPage(null) })
                        Column(Modifier.menuScroll()) { SettingsContent(shown, preferences, units, actions, lists) }
                    }
                    return@CompositionLocalProvider
                }
                Column {
                    Spacer(Modifier.fillMaxWidth().background(Navy).windowInsetsTopHeight(WindowInsets.safeDrawing))
                    // The page takes the focus as the menu opens. Left to the search field, it would bring the keyboard up.
                    Column(Modifier.focusable().menuScroll()) {
                        ProfileHeader(preferences, units, onRename = { renaming = true })
                        SettingsSearchField(query) { query = it }
                        if (query.isNotBlank()) {
                            SettingsFound(query) { setting ->
                                soughtName = setting.name
                                open = setting.page
                                // A row of the menu itself is seen once what was found is gone.
                                if (setting.page == null) query = ""
                            }
                        } else {
                            BadgeRow(stringResource(R.string.howto_how), R.drawable.ic_help, BADGE_GUIDE, summary = null) { guided = true }
                            SettingsList(preferences, units, lists, onOpen = openPage)
                            RefusedBadgeRow()
                            MenuFooter(actions, preferences)
                        }
                    }
                }
            }
        }
    }
    if (guided) {
        MenuGuide(page, actions.learn, actions.demo, onLearn, onOpen = openPage) { guided = false }
    }
    if (renaming) {
        NameDialog(
            title = stringResource(R.string.profile_name),
            current = preferences.profileName.orEmpty(),
            onDismiss = { renaming = false },
        ) { name ->
            renaming = false
            change { it.copy(profileName = shortName(name)) }
        }
    }
}

/** The driver's picture, name and choices at a glance. A tap changes the name. */
@Composable
private fun ProfileHeader(
    preferences: Preferences,
    units: UnitSystem,
    onRename: () -> Unit,
) {
    val sizePx = with(LocalDensity.current) { AVATAR.roundToPx() }
    val picture = rememberVehicleBitmap(preferences.look, sizePx)
    // The language in use, also when it is the device's: "same as the device" says nothing here.
    val locale = LocalResources.current.configuration.locales[0]
    val language = preferences.language?.nativeName ?: locale.getDisplayLanguage(locale).replaceFirstChar { it.titlecase(locale) }
    val voice = stringResource(if (preferences.muted) R.string.voice_muted else preferences.talk.label)
    // The header keeps the brand's dark blue in both themes, so its text is always light.
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .background(Navy)
                .clickable(onClickLabel = stringResource(R.string.profile_change_name), role = Role.Button, onClick = onRename)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start))
                .padding(horizontal = 24.dp, vertical = 20.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                Modifier
                    .size(AVATAR + 16.dp)
                    .background(Color.White.copy(alpha = 0.12f), CircleShape)
                    .border(2.dp, BrandGreen, CircleShape),
        ) {
            if (picture != null) Image(bitmap = picture, contentDescription = null, modifier = Modifier.size(AVATAR))
        }
        Column {
            Text(
                preferences.profileName ?: stringResource(R.string.profile_default_name),
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "$language · ${stringResource(units.label)} · $voice",
                style = MaterialTheme.typography.bodyMedium,
                color = BrandGreen,
            )
            Text(
                stringResource(R.string.profile_local),
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.72f),
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/** What scrolls in the menu, its end clear of the bar at the bottom of the window. */
@Composable
private fun Modifier.menuScroll(): Modifier =
    verticalScroll(rememberScrollState())
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Start))
        .padding(bottom = 16.dp)

@Composable
internal fun VoiceChoices(
    preferences: Preferences,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    GroupTitle(stringResource(R.string.voice))
    Column(Modifier.selectableGroup()) {
        for (level in TalkLevel.entries) {
            Choice(stringResource(level.label), preferences.talk == level) { change { it.copy(talk = level) } }
        }
    }
    SwitchRow(stringResource(R.string.mute), preferences.muted) { muted -> change { it.copy(muted = muted) } }
    GroupTitle(stringResource(R.string.volume))
    Column(Modifier.selectableGroup()) {
        for (volume in VoiceVolume.entries) {
            Choice(stringResource(volume.label), preferences.volume == volume) { change { it.copy(volume = volume) } }
        }
    }
}

/** What of the voice few people change. */
@Composable
internal fun VoiceExtras(
    preferences: Preferences,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    SwitchRow(stringResource(R.string.local_names), preferences.localNames) { on -> change { it.copy(localNames = on) } }
    // Older Android versions cannot send one app's sound to a chosen output.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        GroupTitle(stringResource(R.string.voice_output))
        Column(Modifier.selectableGroup()) {
            for (output in VoiceOutput.entries) {
                Choice(stringResource(output.label), preferences.output == output) { change { it.copy(output = output) } }
            }
        }
    }
}

@Composable
internal fun GroupTitle(
    text: String,
    modifier: Modifier = Modifier,
    /** None on a page that has its own margin. */
    margin: Dp = 24.dp,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.sought(text).padding(horizontal = margin, vertical = 12.dp).semantics { heading() },
    )
}

/** One row of a single-choice group. The whole row is the target, not only the radio. */
@Composable
internal fun Choice(
    label: String,
    selected: Boolean,
    /** What it means, for a choice whose name does not say it all. */
    about: String? = null,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
                .padding(horizontal = 24.dp, vertical = if (about == null) 0.dp else 8.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            about?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** A setting that is on or off. The whole row is the target, not only the switch. */
@Composable
internal fun SwitchRow(
    label: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier =
            Modifier
                .sought(label)
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .toggleable(value = checked, onValueChange = onChange, role = Role.Switch)
                .padding(horizontal = 24.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** A row that opens something. */
@Composable
internal fun MenuRow(
    label: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier =
            Modifier
                .sought(label)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .semantics { role = Role.Button },
    ) {
        Box(
            contentAlignment = Alignment.CenterStart,
            modifier = Modifier.heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/** The round button over the map that opens the menu. */
@Composable
internal fun MenuButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(shape = CircleShape, shadowElevation = 6.dp, modifier = modifier) {
        IconButton(onClick = onClick, modifier = Modifier.size(56.dp)) {
            Icon(painterResource(R.drawable.ic_menu), contentDescription = stringResource(R.string.menu))
        }
    }
}

private val BADGE_GUIDE = Color(0xFF15803D)
