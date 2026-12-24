package app.drawnway.ui

import androidx.annotation.StringRes
import app.drawnway.Phase
import app.drawnway.R
import java.io.File

/** The steps of the tour, in the order they are shown. */
internal enum class GuidePage(
    @param:StringRes val title: Int,
    @param:StringRes val text: Int,
    /** The label of the button the text names, so the two never read differently. */
    @param:StringRes val control: Int? = null,
    /** Whether the picture moves and answers a tap. */
    val moves: Boolean = false,
) {
    // What this app does and others do not comes first.
    Own(R.string.tour_own_title, R.string.tour_own_text, moves = true),
    Avoid(R.string.tour_avoid_title, R.string.tour_avoid_text, moves = true),
    Route(R.string.tour_route_title, R.string.tour_route_text),
    Place(R.string.tour_place_title, R.string.tour_place_text, R.string.search_where),
}

/** The step after [page], staying on the last one. */
internal fun nextStep(
    page: Int,
    count: Int,
): Int = (page + 1).coerceAtMost(count - 1)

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
