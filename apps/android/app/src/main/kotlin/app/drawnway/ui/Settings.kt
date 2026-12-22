package app.drawnway.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.drawnway.AppLanguage
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.RiddenVehicle
import app.drawnway.UnitSystem

private val BADGE_GENERAL = Color(0xFF2AA8C7)
private val BADGE_MAP = Color(0xFF2F9E5B)
private val BADGE_VOICE = Color(0xFF2B7FE0)
private val BADGE_VEHICLE = Color(0xFF7A5AE0)
private val BADGE_SPEED = Color(0xFFE2553D)
private val BADGE_DRIVING = Color(0xFFD9822B)
private val BADGE_OFFLINE = Color(0xFF3D5A80)
private val BADGE_TRIPS = Color(0xFFC2477F)

/** One group of choices. Each has a page of its own, opened from the list in the menu. */
enum class SettingsPage(
    @StringRes val label: Int,
    @DrawableRes val icon: Int,
    /** The colour of its badge: by it a group is found again without reading. */
    val tint: Color,
) {
    General(R.string.settings_general, R.drawable.ic_set_general, BADGE_GENERAL),
    Map(R.string.settings_map, R.drawable.ic_set_map, BADGE_MAP),
    Voice(R.string.settings_voice, R.drawable.ic_volume_on, BADGE_VOICE),
    Vehicle(R.string.settings_vehicle, R.drawable.ic_set_vehicle, BADGE_VEHICLE),
    Speed(R.string.speed, R.drawable.ic_set_speed, BADGE_SPEED),
    Driving(R.string.settings_driving, R.drawable.ic_set_driving, BADGE_DRIVING),
    Offline(R.string.offline_maps, R.drawable.ic_set_offline, BADGE_OFFLINE),
    Trips(R.string.trips, R.drawable.ic_set_trips, BADGE_TRIPS),
}

/** What a group is set to now, shown under its name so the common answer needs no tap. */
@Composable
private fun SettingsPage.summary(
    preferences: Preferences,
    units: UnitSystem,
    lists: MenuLists,
): String? =
    when (this) {
        SettingsPage.General -> {
            val locale = LocalResources.current.configuration.locales[0]
            val language = preferences.language?.nativeName ?: locale.getDisplayLanguage(locale).replaceFirstChar { it.titlecase(locale) }
            "$language · ${stringResource(units.label)}"
        }

        SettingsPage.Map -> {
            stringResource(preferences.theme.label)
        }

        SettingsPage.Voice -> {
            stringResource(if (preferences.muted) R.string.voice_muted else preferences.talk.label)
        }

        SettingsPage.Vehicle -> {
            stringResource(preferences.shape.label)
        }

        SettingsPage.Speed -> {
            stringResource(R.string.speedometer).takeIf { preferences.speedometer }
        }

        SettingsPage.Driving -> {
            null
        }

        SettingsPage.Offline -> {
            lists.maps.size
                .takeIf { it > 0 }
                ?.toString()
        }

        SettingsPage.Trips -> {
            lists.trips.size
                .takeIf { it > 0 }
                ?.toString()
        }
    }

/** The list of groups: a badge, the name, what it is set to, and the way in. */
@Composable
internal fun SettingsList(
    preferences: Preferences,
    units: UnitSystem,
    lists: MenuLists,
    onOpen: (SettingsPage) -> Unit,
) {
    for (page in SettingsPage.entries) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .clickable(role = Role.Button) { onOpen(page) }
                    .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(40.dp).background(page.tint, CircleShape)) {
                Icon(painterResource(page.icon), contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
            }
            Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                Text(stringResource(page.label), style = MaterialTheme.typography.bodyLarge)
                page.summary(preferences, units, lists)?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Icon(
                painterResource(R.drawable.ic_chevron),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** The top of a page: the way back and what the page is. */
@Composable
internal fun SettingsTitle(
    page: SettingsPage,
    onBack: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .background(Navy)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Start))
                .padding(horizontal = 8.dp, vertical = 8.dp),
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
            Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.back), tint = Color.White)
        }
        Text(
            stringResource(page.label),
            style = MaterialTheme.typography.titleLarge,
            color = Color.White,
            modifier = Modifier.padding(start = 8.dp).semantics { heading() },
        )
    }
}

/** The choices of one group. */
@Composable
internal fun SettingsContent(
    page: SettingsPage,
    preferences: Preferences,
    units: UnitSystem,
    actions: MenuActions,
    lists: MenuLists,
    onDownload: () -> Unit,
) {
    val change = actions.change
    when (page) {
        SettingsPage.General -> {
            GeneralChoices(preferences, actions)
            ScreenChoices(preferences, change)
        }

        SettingsPage.Map -> {
            MapChoices(preferences, change)
        }

        SettingsPage.Voice -> {
            VoiceChoices(preferences, change)
            VoicePicker(preferences, actions)
        }

        SettingsPage.Vehicle -> {
            RiddenVehicleChoices(preferences, change)
            VehicleChoices(preferences, change)
            // Only a car can be a large one.
            if (preferences.ridden == RiddenVehicle.Car) LargeVehicleSection(preferences, units, change)
            PlateSection(preferences, change)
            TrackerSection(lists.tracker, actions.tracker)
        }

        SettingsPage.Speed -> {
            SpeedChoices(preferences, units, change)
        }

        SettingsPage.Driving -> {
            RoadRouteChoices(preferences, change)
            AlwaysAvoidedSection()
            BreakChoices(preferences, change)
        }

        SettingsPage.Offline -> {
            OfflineMapsSection(lists.maps, lists.hasRoute, actions.offline, onDownload)
        }

        SettingsPage.Trips -> {
            TripsSection(lists.trips, actions.exportTrips, actions.clearTrips)
        }
    }
}

@Composable
private fun GeneralChoices(
    preferences: Preferences,
    actions: MenuActions,
) {
    GroupTitle(stringResource(R.string.language))
    Column(Modifier.selectableGroup()) {
        Choice(stringResource(R.string.language_system), preferences.language == null) { actions.chooseLanguage(null) }
        for (language in AppLanguage.entries) {
            Choice(language.nativeName, preferences.language == language) { actions.chooseLanguage(language) }
        }
    }
    GroupTitle(stringResource(R.string.units))
    Column(Modifier.selectableGroup()) {
        Choice(stringResource(R.string.language_system), preferences.units == null) { actions.change { it.copy(units = null) } }
        for (system in UnitSystem.entries) {
            Choice(stringResource(system.label), preferences.units == system) { actions.change { it.copy(units = system) } }
        }
    }
}
