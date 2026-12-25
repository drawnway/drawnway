package app.drawnway.ui

import androidx.annotation.StringRes
import app.drawnway.R
import app.drawnway.searchKey

/** The subjects of the guide are found by the moment they are of use. */
internal enum class HowToGroup(
    @param:StringRes val title: Int,
) {
    Route(R.string.howto_group_route),
    Way(R.string.howto_group_way),
    Trip(R.string.howto_group_trip),
    Vehicle(R.string.howto_group_vehicle),
    Keep(R.string.howto_group_keep),
}

/** The names of the buttons a text speaks of, so the two never read differently. */
private fun labels(
    @StringRes vararg ids: Int,
): List<Int> = ids.asList()

/** What the app does that is worth being shown how. */
internal enum class HowTo(
    val group: HowToGroup,
    @param:StringRes val title: Int,
    @param:StringRes val text: Int,
    val controls: List<Int>,
    /** Where in the menu it is set, for the button that leads there. */
    val page: SettingsPage? = null,
    /** The moving picture of the opening that shows it. */
    val picture: GuidePage? = null,
) {
    Own(
        HowToGroup.Route,
        R.string.howto_own,
        R.string.howto_own_text,
        labels(R.string.open_route, R.string.draw_route, R.string.join_route),
        picture = GuidePage.Own,
    ),
    Draw(
        HowToGroup.Route,
        R.string.howto_draw,
        R.string.howto_draw_text,
        labels(R.string.draw_route, R.string.draw_add, R.string.draw_by_hand, R.string.plan_lock, R.string.draw_ways),
    ),
    Check(HowToGroup.Route, R.string.howto_check, R.string.howto_check_text, labels(R.string.recalculate, R.string.keep_my_route)),
    Loop(
        HowToGroup.Route,
        R.string.howto_loop,
        R.string.howto_loop_text,
        labels(R.string.draw_route, R.string.plan_more, R.string.plan_loop),
    ),
    Record(HowToGroup.Route, R.string.howto_record, R.string.howto_record_text, labels(R.string.record_route)),
    Stages(
        HowToGroup.Route,
        R.string.howto_stages,
        R.string.howto_stages_text,
        labels(R.string.folder_put, R.string.stages_on, R.string.stage_earlier, R.string.stage_later),
    ),
    Rehearse(HowToGroup.Route, R.string.howto_rehearse, R.string.howto_rehearse_text, labels(R.string.route_details, R.string.rehearse)),
    Avoid(
        HowToGroup.Way,
        R.string.howto_avoid,
        R.string.howto_avoid_text,
        labels(R.string.menu, R.string.refused_list_title, R.string.avoided_lift, R.string.refused_hours_always),
        SettingsPage.Driving,
        GuidePage.Avoid,
    ),
    Ways(
        HowToGroup.Way,
        R.string.howto_ways,
        R.string.howto_ways_text,
        labels(R.string.search_where, R.string.place_route, R.string.settings_routes),
        SettingsPage.Driving,
    ),
    Lights(
        HowToGroup.Way,
        R.string.howto_lights,
        R.string.howto_lights_text,
        labels(R.string.settings_routes, R.string.light_crossings),
        SettingsPage.Driving,
    ),
    Tolls(HowToGroup.Way, R.string.howto_tolls, R.string.howto_tolls_text, labels(R.string.route_details, R.string.toll_correct)),
    Speed(
        HowToGroup.Trip,
        R.string.howto_speed,
        R.string.howto_speed_text,
        labels(R.string.settings_alerts, R.string.speed_warning, R.string.just_drive, R.string.sign_warning),
        SettingsPage.Speed,
    ),
    Signs(HowToGroup.Trip, R.string.howto_signs, R.string.howto_signs_text, labels()),
    Closed(HowToGroup.Trip, R.string.howto_closed, R.string.howto_closed_text, labels(R.string.closed_ahead)),
    Nearby(HowToGroup.Trip, R.string.howto_nearby, R.string.howto_nearby_text, labels(R.string.nearby_along)),
    Note(
        HowToGroup.Trip,
        R.string.howto_note,
        R.string.howto_note_text,
        labels(R.string.note_write, R.string.note_record, R.string.note_add, R.string.route_details),
    ),
    Voice(HowToGroup.Trip, R.string.howto_voice, R.string.howto_voice_text, labels(R.string.command_say, R.string.command_examples)),
    Electric(
        HowToGroup.Vehicle,
        R.string.howto_electric,
        R.string.howto_electric_text,
        labels(
            R.string.menu,
            R.string.settings_vehicle,
            R.string.electric_on,
            R.string.electric_find,
            R.string.route_details,
            R.string.reach_open,
        ),
        SettingsPage.Vehicle,
        GuidePage.Electric,
    ),
    Large(
        HowToGroup.Vehicle,
        R.string.howto_large,
        R.string.howto_large_text,
        labels(R.string.settings_vehicle, R.string.ridden_truck),
        SettingsPage.Vehicle,
    ),
    Tracker(
        HowToGroup.Vehicle,
        R.string.howto_tracker,
        R.string.howto_tracker_text,
        labels(R.string.settings_vehicle, R.string.tracker_check, R.string.tracker_locate),
        SettingsPage.Vehicle,
    ),
    Plate(
        HowToGroup.Vehicle,
        R.string.howto_plate,
        R.string.howto_plate_text,
        labels(R.string.settings_vehicle, R.string.plate_go_around),
        SettingsPage.Vehicle,
    ),
    Offline(
        HowToGroup.Keep,
        R.string.howto_offline,
        R.string.howto_offline_text,
        labels(R.string.menu, R.string.offline_maps),
        SettingsPage.Offline,
    ),
    OwnVoice(
        HowToGroup.Keep,
        R.string.howto_myvoice,
        R.string.howto_myvoice_text,
        labels(R.string.settings_voice, R.string.voice_record, R.string.voice_pack_import),
        SettingsPage.Voice,
    ),
    Backup(
        HowToGroup.Keep,
        R.string.howto_backup,
        R.string.howto_backup_text,
        labels(R.string.backup_save, R.string.backup_restore, R.string.cloud_title, R.string.folder_copy_switch),
    ),
}

/** The subjects of a page of the menu, or all of them with none. */
internal fun howTosOf(page: SettingsPage?): List<HowTo> = HowTo.entries.filter { page == null || it.page == page }

/** Those with every word of [query] in what [textOf] says of them, in any order, with no regard for accents or case. */
internal fun List<HowTo>.about(
    query: String,
    textOf: (HowTo) -> String,
): List<HowTo> {
    val words = searchKey(query).split(' ').filter { it.isNotEmpty() }
    if (words.isEmpty()) return this
    return filter { subject ->
        val said = searchKey(textOf(subject))
        words.all { it in said }
    }
}
