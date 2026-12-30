package app.drawnway

import androidx.annotation.StringRes
import app.drawnway.core.Forbidden
import java.time.LocalDateTime

/**
 * A tip shown once, where what it tells of is at hand and before the vehicle moves: none
 * belongs to a trip under way. The order here is the order they are shown in.
 */
enum class Hint(
    @param:StringRes val text: Int,
    /** The label of the button the text names. */
    @param:StringRes val control: Int? = null,
) {
    Guide(R.string.hint_guide, R.string.howto_how),
    RouteOptions(R.string.hint_route_options),
    Details(R.string.hint_details, R.string.route_details),
    PressMap(R.string.hint_press_map),
    BannerTouch(R.string.hint_banner_touch),
    SmallWindow(R.string.hint_small_window),
    ;

    /** Whether the screen shows what this tip is about. */
    internal fun fits(state: UiState): Boolean =
        when (this) {
            Guide -> state.phase == Phase.Idle

            RouteOptions -> state.phase == Phase.Idle && state.saved.isNotEmpty()

            // A place with no road known to it has no turns to say again.
            Details, PressMap, BannerTouch -> state.phase == Phase.Ready && state.route?.toPlace == null

            SmallWindow -> state.phase == Phase.Ready && state.preferences.floatingWindow && state.smallWindows
        }
}

/**
 * The tip to show now, if any: the first one not seen yet that fits the screen. None while
 * something went wrong, a place is being looked at or the route asks for a decision, which have
 * the panel to themselves. Nor while the first screen offers something: with a tip on top the ways
 * to start would be pushed out of it.
 */
internal fun UiState.hint(now: LocalDateTime = LocalDateTime.now()): Hint? {
    val quiet = !preferences.hints || problem != null || place != null
    val asked = question().isNotEmpty() || forbidden() != Forbidden.NONE || (phase == Phase.Idle && offers(now) > 0)
    return if (quiet || asked) null else Hint.entries.firstOrNull { it !in preferences.hintsSeen && it.fits(this) }
}

/** How many things the first screen offers above the ways to start. */
internal fun UiState.offers(now: LocalDateTime): Int =
    listOf(
        resumable?.place != null || resumableRoute() != null,
        driven != DrivenWay.None,
        parked != null,
        tracker.ready,
        usualTrip(now) != null,
    ).count { it }

/** The tips already seen, as stored. Names this version does not know are left out. */
internal fun hintsOf(stored: String): Set<Hint> {
    val names = stored.split(',').toHashSet()
    return Hint.entries.filterTo(mutableSetOf()) { it.name in names }
}

internal fun Set<Hint>.stored(): String = joinToString(",") { it.name }
