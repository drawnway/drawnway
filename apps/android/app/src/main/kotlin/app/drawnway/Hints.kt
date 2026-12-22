package app.drawnway

import androidx.annotation.StringRes

/**
 * A tip shown once, where what it tells of is at hand and before the vehicle moves: none
 * belongs to a trip under way. The order here is the order they are shown in.
 */
enum class Hint(
    @param:StringRes val text: Int,
) {
    RouteOptions(R.string.hint_route_options),
    BannerTouch(R.string.hint_banner_touch),
    SmallWindow(R.string.hint_small_window),
    ;

    /** Whether the screen shows what this tip is about. */
    internal fun fits(state: UiState): Boolean =
        when (this) {
            RouteOptions -> state.phase == Phase.Idle && state.saved.isNotEmpty()

            // A place with no road known to it has no turns to say again.
            BannerTouch -> state.phase == Phase.Ready && state.route?.toPlace == null

            SmallWindow -> state.phase == Phase.Ready && state.preferences.floatingWindow && state.smallWindows
        }
}

/**
 * The tip to show now, if any: the first one not seen yet that fits the screen. None while
 * something went wrong or a place is being looked at, which have the panel to themselves.
 */
internal fun UiState.hint(): Hint? {
    val quiet = !preferences.hints || problem != null || place != null
    return if (quiet) null else Hint.entries.firstOrNull { it !in preferences.hintsSeen && it.fits(this) }
}

/** The tips already seen, as stored. Names this version does not know are left out. */
internal fun hintsOf(stored: String): Set<Hint> {
    val names = stored.split(',').toHashSet()
    return Hint.entries.filterTo(mutableSetOf()) { it.name in names }
}

internal fun Set<Hint>.stored(): String = joinToString(",") { it.name }
