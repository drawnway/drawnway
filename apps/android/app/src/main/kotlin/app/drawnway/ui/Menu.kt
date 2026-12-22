package app.drawnway.ui

import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.drawnway.AppLanguage
import app.drawnway.OfflineArea
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.TalkLevel
import app.drawnway.TripEntry
import app.drawnway.UnitSystem
import app.drawnway.VehicleColor
import app.drawnway.VehicleShape
import app.drawnway.VoiceOutput
import app.drawnway.VoiceVolume
import app.drawnway.core.MapArea

private val TILE_PICTURE = 64.dp
private val AVATAR = 64.dp

/** What the menu can change. One value, so the screen passes it down whole. */
class MenuActions(
    /** The language is apart from the rest: the screen is rebuilt when it changes. */
    val chooseLanguage: (AppLanguage?) -> Unit,
    val change: ((Preferences) -> Preferences) -> Unit,
    val installVoice: () -> Unit,
    /** Asks where to save a backup of the choices and the routes. */
    val saveBackup: () -> Unit,
    /** Asks for a backup to bring back. */
    val restoreBackup: () -> Unit,
    val clearTrips: () -> Unit,
    val offline: OfflineActions,
    /** The map reports the part it shows, so that part can be downloaded. */
    val mapMoved: (MapArea) -> Unit,
)

/** What the menu lists besides the choices. */
class MenuLists(
    val trips: List<TripEntry>,
    val maps: List<OfflineArea>,
    val hasRoute: Boolean,
)

/**
 * The side menu: who is driving, then every choice the app has, then what the app is.
 *
 * Everything shown here is kept on this device. There is no account behind the profile.
 */
@Composable
fun Menu(
    preferences: Preferences,
    units: UnitSystem,
    actions: MenuActions,
    lists: MenuLists,
    modifier: Modifier = Modifier,
) {
    var renaming by rememberSaveable { mutableStateOf(false) }
    var showAbout by rememberSaveable { mutableStateOf(false) }
    val change = actions.change
    ModalDrawerSheet(modifier) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            ProfileHeader(preferences, units, onRename = { renaming = true })
            VoiceChoices(preferences, change)
            SpeedChoices(preferences, units, change)
            GroupTitle(stringResource(R.string.units))
            Column(Modifier.selectableGroup()) {
                Choice(stringResource(R.string.language_system), preferences.units == null) { change { it.copy(units = null) } }
                for (system in UnitSystem.entries) {
                    Choice(stringResource(system.label), preferences.units == system) { change { it.copy(units = system) } }
                }
            }
            GroupTitle(stringResource(R.string.language))
            Column(Modifier.selectableGroup()) {
                Choice(stringResource(R.string.language_system), preferences.language == null) { actions.chooseLanguage(null) }
                for (language in AppLanguage.entries) {
                    Choice(language.nativeName, preferences.language == language) { actions.chooseLanguage(language) }
                }
            }
            VehicleChoices(preferences, change)
            AppearanceChoices(preferences, change)
            OfflineMapsSection(lists.maps, lists.hasRoute, actions.offline)
            TripsSection(lists.trips, actions.clearTrips)
            HorizontalDivider(Modifier.padding(top = 16.dp))
            MenuRow(stringResource(R.string.backup_save), onClick = actions.saveBackup)
            MenuRow(stringResource(R.string.backup_restore), onClick = actions.restoreBackup)
            MenuRow(stringResource(R.string.about), onClick = { showAbout = true })
        }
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
    if (showAbout) AboutDialog(onDismiss = { showAbout = false })
}

/** The driver's picture, name and choices at a glance. A tap changes the name. */
@Composable
private fun ProfileHeader(
    preferences: Preferences,
    units: UnitSystem,
    onRename: () -> Unit,
) {
    val sizePx = with(LocalDensity.current) { AVATAR.roundToPx() }
    val picture = rememberVehicleBitmap(preferences.shape, preferences.color, sizePx)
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
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Start))
                .padding(horizontal = 24.dp, vertical = 20.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                Modifier
                    .size(AVATAR + 16.dp)
                    .background(Color.White.copy(alpha = 0.12f), CircleShape)
                    .border(2.dp, RouteGreen, CircleShape),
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
                color = RouteGreen,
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

@Composable
private fun VoiceChoices(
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
private fun VehicleChoices(
    preferences: Preferences,
    change: ((Preferences) -> Preferences) -> Unit,
) {
    GroupTitle(stringResource(R.string.vehicle_icon))
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.selectableGroup().fillMaxWidth().padding(horizontal = 16.dp),
    ) {
        for (shape in VehicleShape.entries) {
            VehicleTile(
                shape = shape,
                color = preferences.color,
                selected = preferences.shape == shape,
                onClick = { change { it.copy(shape = shape) } },
                modifier = Modifier.weight(1f),
            )
        }
    }
    GroupTitle(stringResource(R.string.vehicle_color))
    Row(modifier = Modifier.selectableGroup().fillMaxWidth().padding(horizontal = 16.dp)) {
        for (color in VehicleColor.entries) {
            ColorDot(
                color = color,
                selected = preferences.color == color,
                onClick = { change { it.copy(color = color) } },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** A vehicle shape drawn in the chosen color, with its name under it. */
@Composable
private fun VehicleTile(
    shape: VehicleShape,
    color: VehicleColor,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val sizePx = with(LocalDensity.current) { TILE_PICTURE.roundToPx() }
    val picture = rememberVehicleBitmap(shape, color, sizePx)
    val outline = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier =
            modifier
                .clip(RoundedCornerShape(16.dp))
                .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
                .border(if (selected) 3.dp else 1.dp, outline, RoundedCornerShape(16.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 4.dp, vertical = 10.dp),
    ) {
        if (picture != null) {
            Image(bitmap = picture, contentDescription = null, modifier = Modifier.size(TILE_PICTURE))
        } else {
            Spacer(Modifier.size(TILE_PICTURE))
        }
        // A long name wraps under its picture instead of being cut.
        Text(stringResource(shape.label), style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
    }
}

@Composable
private fun ColorDot(
    color: VehicleColor,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val name = stringResource(color.label)
    val outline = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
    Box(
        contentAlignment = Alignment.Center,
        // The row shares its width between the colors, so all six fit on a narrow screen.
        modifier =
            modifier
                .height(52.dp)
                .clip(RoundedCornerShape(26.dp))
                .selectable(selected = selected, onClick = onClick, role = Role.RadioButton)
                .semantics { contentDescription = name },
    ) {
        Box(
            Modifier
                .size(if (selected) 44.dp else 40.dp)
                .border(if (selected) 4.dp else 1.dp, outline, CircleShape)
                .padding(if (selected) 6.dp else 1.dp)
                .background(Color(color.argb), CircleShape),
        )
    }
}

@Composable
internal fun GroupTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp).semantics { heading() },
    )
}

/** One row of a single-choice group. The whole row is the target, not only the radio. */
@Composable
internal fun Choice(
    label: String,
    selected: Boolean,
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
                .padding(horizontal = 24.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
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
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 24.dp),
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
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
