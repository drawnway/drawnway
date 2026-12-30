package app.drawnway.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.AppLanguage
import app.drawnway.Preferences
import app.drawnway.R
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
    // In the order they are changed: the car and the way first, the app itself last.
    Vehicle(R.string.settings_vehicle, R.drawable.ic_set_vehicle, BADGE_VEHICLE),
    Driving(R.string.settings_routes, R.drawable.ic_set_driving, BADGE_DRIVING),
    Speed(R.string.settings_alerts, R.drawable.ic_set_speed, BADGE_SPEED),
    Voice(R.string.settings_voice, R.drawable.ic_volume_on, BADGE_VOICE),
    Map(R.string.settings_map, R.drawable.ic_set_map, BADGE_MAP),
    Offline(R.string.offline_maps, R.drawable.ic_set_offline, BADGE_OFFLINE),
    Trips(R.string.trips, R.drawable.ic_set_trips, BADGE_TRIPS),
    General(R.string.settings_general, R.drawable.ic_set_general, BADGE_GENERAL),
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
            stringResource(R.string.alerts_off).takeIf { !preferences.roadAlerts }
        }

        SettingsPage.Driving -> {
            stringResource(preferences.routeChoice.label)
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

/** The saved places, then the list of groups: a badge, the name, what it is set to, and the way in. */
@Composable
internal fun SettingsList(
    preferences: Preferences,
    units: UnitSystem,
    lists: MenuLists,
    onOpen: (SettingsPage) -> Unit,
) {
    SavedPlacesRow()
    for (page in SettingsPage.entries) {
        BadgeRow(stringResource(page.label), page.icon, page.tint, page.summary(preferences, units, lists)) { onOpen(page) }
    }
}

private const val LARGE_LETTERS = 1.3f

/** The top of a page: the way back and what the page is. */
@Composable
internal fun SettingsTitle(
    page: SettingsPage,
    onHow: () -> Unit,
    onBack: () -> Unit,
) {
    PageTitle(stringResource(page.label), onBack) {
        if (howTosOf(page).isEmpty()) return@PageTitle
        val how = stringResource(R.string.howto_how)
        // Beside the words in large letters the name of the page would break in the middle of a word.
        if (LocalDensity.current.fontScale >= LARGE_LETTERS) {
            IconButton(onClick = onHow) { Icon(painterResource(R.drawable.ic_help), how, tint = Color.White) }
        } else {
            TextButton(onClick = onHow, modifier = Modifier.heightIn(min = 48.dp)) { Text(how, color = Color.White) }
        }
    }
}

/** The dark bar over a page, with room at its end for one thing to do. */
@Composable
internal fun PageTitle(
    title: String,
    onBack: () -> Unit,
    end: @Composable () -> Unit = {},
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
            title,
            style = MaterialTheme.typography.titleLarge,
            color = Color.White,
            modifier = Modifier.weight(1f).padding(start = 8.dp).semantics { heading() },
        )
        end()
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
            MoreChoices(page) { VoiceExtras(preferences, change) }
        }

        SettingsPage.Vehicle -> {
            VehiclePage(preferences, units, actions, lists)
        }

        SettingsPage.Speed -> {
            AlertsPage(preferences, units, change)
        }

        SettingsPage.Driving -> {
            RoadRouteChoices(preferences, change)
            RefusedMenuRow()
            WayBackChoices(preferences, change)
            MoreChoices(page) {
                RoadRouteExtras(preferences, change)
                MissedTurnChoices(preferences, lists.hasMissedTurns, actions.forgetMissed, change)
                LearnedTripChoices(preferences, lists.hasLearnedTrips, actions.forgetLearned, change)
                BreakChoices(preferences, change)
            }
        }

        SettingsPage.Offline -> {
            RegionsSection(preferences, actions.offline.regions, change)
            OfflineMapsSection(lists.maps, lists.hasRoute, actions.offline, lists.part)
        }

        SettingsPage.Trips -> {
            PlannedSection(preferences, actions.planned, change)
            TripsSection(lists.trips, actions.exportTrips, actions.clearTrips, actions.removeTrip)
            TripCostSection(lists.trips, preferences, change, actions.saveTrips)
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
