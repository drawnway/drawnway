package app.drawnway.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.drawnway.R
import app.drawnway.searchKey

/** One thing to set, found by its [name]. */
internal class Setting(
    @param:StringRes val name: Int,
    /** The page it is on. Null for a row of the menu itself. */
    val page: SettingsPage?,
    /** Whether it is under the choices few people change. */
    val advanced: Boolean = false,
    /** Text beside it that says the name people know it by, when its own name does not. */
    @param:StringRes val told: Int? = null,
)

/** Everything there is to set. A row that is not here cannot be searched, which a test looks for. */
internal val SETTINGS: List<Setting> =
    listOf(
        Setting(R.string.ridden_vehicle, SettingsPage.Vehicle),
        Setting(R.string.garage_add, SettingsPage.Vehicle),
        Setting(R.string.vehicle_icon, SettingsPage.Vehicle),
        Setting(R.string.vehicle_color, SettingsPage.Vehicle),
        Setting(R.string.vehicle_theme, SettingsPage.Vehicle),
        Setting(R.string.electric_title, SettingsPage.Vehicle),
        Setting(R.string.electric_on, SettingsPage.Vehicle),
        Setting(R.string.ridden_truck, SettingsPage.Vehicle),
        Setting(R.string.plate_warnings, SettingsPage.Vehicle),
        Setting(R.string.tracker_title, SettingsPage.Vehicle, told = R.string.tracker_address),
        Setting(R.string.route_style, SettingsPage.Driving),
        Setting(R.string.light_crossings, SettingsPage.Driving),
        Setting(R.string.route_avoid_highways, SettingsPage.Driving),
        Setting(R.string.route_avoid_tolls, SettingsPage.Driving),
        Setting(R.string.route_avoid_ferries, SettingsPage.Driving),
        Setting(R.string.route_avoid_unpaved, SettingsPage.Driving),
        Setting(R.string.route_avoid_low_emission, SettingsPage.Driving),
        Setting(R.string.route_avoid_floods, SettingsPage.Driving),
        Setting(R.string.refused_list_title, SettingsPage.Driving),
        Setting(R.string.way_back, SettingsPage.Driving),
        Setting(R.string.leaving_said, SettingsPage.Driving),
        Setting(R.string.road_unlit_counts, SettingsPage.Driving, advanced = true),
        Setting(R.string.usual_first, SettingsPage.Driving, advanced = true),
        Setting(R.string.lit_streets, SettingsPage.Driving, advanced = true),
        Setting(R.string.prefer_lit, SettingsPage.Driving, advanced = true),
        Setting(R.string.ask_recalculate, SettingsPage.Driving, advanced = true),
        Setting(R.string.offer_parking, SettingsPage.Driving, advanced = true),
        Setting(R.string.aboard_title, SettingsPage.Driving, advanced = true),
        Setting(R.string.missed_turns, SettingsPage.Driving, advanced = true),
        Setting(R.string.missed_turns_earlier, SettingsPage.Driving, advanced = true),
        Setting(R.string.learned_trips, SettingsPage.Driving, advanced = true),
        Setting(R.string.learned_trips_offer, SettingsPage.Driving, advanced = true),
        Setting(R.string.breaks, SettingsPage.Driving, advanced = true),
        Setting(R.string.break_suggest, SettingsPage.Driving, advanced = true),
        Setting(R.string.lookups_switch, SettingsPage.Speed),
        Setting(R.string.speedometer, SettingsPage.Speed),
        Setting(R.string.road_limits, SettingsPage.Speed),
        Setting(R.string.sign_warning, SettingsPage.Speed),
        Setting(R.string.speed_warning, SettingsPage.Speed),
        Setting(R.string.speed_sound, SettingsPage.Speed),
        Setting(R.string.alerts_all, SettingsPage.Speed),
        Setting(R.string.camera_alerts, SettingsPage.Speed),
        Setting(R.string.cameras_only_over, SettingsPage.Speed),
        Setting(R.string.red_light_alerts, SettingsPage.Speed),
        Setting(R.string.bump_alerts, SettingsPage.Speed),
        Setting(R.string.school_alerts, SettingsPage.Speed),
        Setting(R.string.toll_alerts, SettingsPage.Speed),
        Setting(R.string.closed_alerts, SettingsPage.Speed),
        Setting(R.string.flood_alerts, SettingsPage.Speed),
        Setting(R.string.weather_tell, SettingsPage.Speed),
        Setting(R.string.zone_alerts, SettingsPage.Speed, advanced = true),
        Setting(R.string.crossing_alerts, SettingsPage.Speed, advanced = true),
        Setting(R.string.rough_alerts, SettingsPage.Speed, advanced = true),
        Setting(R.string.low_emission_alerts, SettingsPage.Speed, advanced = true),
        Setting(R.string.sun_glare_alerts, SettingsPage.Speed, advanced = true),
        Setting(R.string.own_alerts_switch, SettingsPage.Speed),
        Setting(R.string.nearby_camera_alerts, SettingsPage.Speed, advanced = true),
        Setting(R.string.toll_price_said, SettingsPage.Speed, advanced = true),
        Setting(R.string.kept_warnings, SettingsPage.Speed, advanced = true),
        Setting(R.string.timed_limits, SettingsPage.Speed, advanced = true),
        Setting(R.string.road_limit_estimates, SettingsPage.Speed, advanced = true),
        Setting(R.string.limit_only_above, SettingsPage.Speed, advanced = true),
        Setting(R.string.speed_margin_title, SettingsPage.Speed, advanced = true),
        Setting(R.string.voice, SettingsPage.Voice),
        Setting(R.string.mute, SettingsPage.Voice),
        Setting(R.string.volume, SettingsPage.Voice),
        Setting(R.string.voice_choice, SettingsPage.Voice),
        Setting(R.string.voice_record, SettingsPage.Voice),
        Setting(R.string.voice_output, SettingsPage.Voice, advanced = true),
        Setting(R.string.local_names, SettingsPage.Voice, advanced = true),
        Setting(R.string.theme, SettingsPage.Map),
        Setting(R.string.map_view, SettingsPage.Map),
        Setting(R.string.map_distance, SettingsPage.Map),
        Setting(R.string.clear_colors, SettingsPage.Map, advanced = true),
        Setting(R.string.north_up, SettingsPage.Map, advanced = true),
        Setting(R.string.junction_view, SettingsPage.Map, advanced = true),
        Setting(R.string.road_name, SettingsPage.Map, advanced = true),
        Setting(R.string.road_marks, SettingsPage.Map, advanced = true),
        Setting(R.string.buildings_3d, SettingsPage.Map, advanced = true),
        Setting(R.string.regions_title, SettingsPage.Offline),
        Setting(R.string.regions_wifi, SettingsPage.Offline),
        Setting(R.string.offline_download_area, SettingsPage.Offline),
        Setting(R.string.planned_drives, SettingsPage.Trips),
        Setting(R.string.calendar_switch, SettingsPage.Trips),
        Setting(R.string.trips, SettingsPage.Trips),
        Setting(R.string.trips_export, SettingsPage.Trips),
        Setting(R.string.trips_clear, SettingsPage.Trips),
        Setting(R.string.language, SettingsPage.General),
        Setting(R.string.units, SettingsPage.General),
        Setting(R.string.battery_saver, SettingsPage.General),
        Setting(R.string.hints, SettingsPage.General),
        Setting(R.string.vibrate, SettingsPage.General, advanced = true),
        Setting(R.string.road_alert_popups, SettingsPage.General, advanced = true),
        Setting(R.string.over_lock_screen, SettingsPage.General, advanced = true),
        Setting(R.string.floating_window, SettingsPage.General, advanced = true),
        Setting(R.string.music_buttons, SettingsPage.General, advanced = true),
        Setting(R.string.saved_places, null),
        Setting(R.string.backup_save, null),
        Setting(R.string.backup_restore, null),
        Setting(R.string.cloud_title, null, told = R.string.cloud_help),
        Setting(R.string.folder_copy_switch, null),
        Setting(R.string.where_to_draw, null),
        Setting(R.string.report_problem, null),
        Setting(R.string.bug_report, null),
        Setting(R.string.terms_menu, null),
        Setting(R.string.privacy, null),
        Setting(R.string.about, null),
    )

private const val QUERY_CHARS = 60

/**
 * The settings with every word of [query] in their name, in that of their page or in what is told beside them,
 * with no regard for accents or case.
 */
internal fun settingsNamed(
    query: String,
    nameOf: (Int) -> String,
): List<Setting> {
    val words = searchKey(query).split(' ').filter { it.isNotEmpty() }
    if (words.isEmpty()) return emptyList()
    val (named, onPage) =
        SETTINGS
            .filter { setting ->
                val said = searchKey(listOfNotNull(setting.name, setting.page?.label, setting.told).joinToString(" ", transform = nameOf))
                words.all { it in said }
            }.partition { setting -> searchKey(nameOf(setting.name)).let { name -> words.all { it in name } } }
    return named + onPage
}

/** The field that finds a setting by its name. */
@Composable
internal fun SettingsSearchField(
    query: String,
    onQuery: (String) -> Unit,
) {
    OutlinedTextField(
        value = query,
        onValueChange = { onQuery(it.take(QUERY_CHARS)) },
        label = { Text(stringResource(R.string.settings_search)) },
        singleLine = true,
        leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
        trailingIcon = {
            if (query.isNotEmpty()) {
                IconButton(onClick = { onQuery("") }) {
                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.search_clear))
                }
            }
        },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
    )
}

/** What was found, each with the page it is on. A tap goes there. */
@Composable
internal fun SettingsFound(
    query: String,
    onOpen: (Setting) -> Unit,
) {
    val resources = LocalResources.current
    val found = remember(query, resources) { settingsNamed(query, resources::getString) }
    if (found.isEmpty()) Text(stringResource(R.string.howto_none), Modifier.padding(24.dp))
    for (setting in found) {
        Column(
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button) { onOpen(setting) }
                .heightIn(min = 56.dp)
                .padding(horizontal = 24.dp, vertical = 8.dp),
        ) {
            Text(stringResource(setting.name), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(setting.page?.label ?: R.string.menu),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
