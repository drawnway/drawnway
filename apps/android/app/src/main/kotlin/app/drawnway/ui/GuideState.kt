package app.drawnway.ui

import androidx.annotation.StringRes
import app.drawnway.Phase
import app.drawnway.R
import java.io.File

/** What the pictures of the tour and of the guide show. */
internal enum class GuidePage(
    @param:StringRes val title: Int,
    @param:StringRes val text: Int,
    /** The label of the button the text names, so the two never read differently. */
    @param:StringRes val control: Int? = null,
    /** What a tap on the picture does, for one that moves. */
    @param:StringRes val tap: Int? = null,
) {
    // What this app does and others do not comes first.
    Why(R.string.tour_why_title, R.string.tour_why_text),
    Own(R.string.tour_own_title, R.string.tour_own_text, tap = R.string.tour_tap),
    Avoid(R.string.tour_avoid_title, R.string.tour_avoid_text, tap = R.string.tour_tap),
    Electric(R.string.tour_electric_title, R.string.tour_electric_text, tap = R.string.tour_electric_tap),
    Route(R.string.tour_route_title, R.string.tour_route_text),
    Place(R.string.tour_place_title, R.string.tour_place_text, R.string.search_where),
    Ahead(R.string.tour_ahead_title, R.string.tour_ahead_text, R.string.own_alert_mark),
    Free(R.string.tour_free_title, R.string.tour_free_text),
}

/** The tour itself: what this app does and others do not. The rest is taught where it is used, and in the guide of the menu. */
internal val TOUR: List<GuidePage> = listOf(GuidePage.Why, GuidePage.Own, GuidePage.Route, GuidePage.Avoid, GuidePage.Ahead, GuidePage.Free)

/** Whether the tour may be left from [page]. The first time every step is seen; asked for from the menu, it is left at any. */
internal fun mayLeaveTour(
    page: Int,
    count: Int,
    required: Boolean,
): Boolean = !required || page == count - 1

/** The step after [page], staying on the last one. */
internal fun nextStep(
    page: Int,
    count: Int,
): Int = (page + 1).coerceAtMost(count - 1)

/**
 * The step a tap on Next leads to. Two quick taps move two steps, except in a [required] tour: there the next one is
 * counted from the step that came to rest on screen, so none goes by unseen.
 */
internal fun stepAhead(
    settled: Int,
    target: Int,
    count: Int,
    required: Boolean,
): Int = nextStep(if (required) settled else target, count)

/** The step before [page], staying on the first one. */
internal fun previousStep(page: Int): Int = (page - 1).coerceAtLeast(0)

/** The tour never covers a trip, even one asked for from the menu just before it began. */
internal fun WelcomeStep?.during(phase: Phase): WelcomeStep? = takeUnless { it == WelcomeStep.Tour && phase == Phase.Driving }

/**
 * Whether this install already holds routes or trips. An update must not stop someone who knows
 * the app with a tour. The names are those the drive session keeps its files under.
 */
internal fun usedBefore(filesDir: File): Boolean {
    val routes = File(filesDir, "routes").list().orEmpty()
    return routes.isNotEmpty() || File(filesDir, "trips.tsv").exists()
}
