package app.drawnway

import app.drawnway.core.CoreEvent
import app.drawnway.core.Point
import app.drawnway.core.Update

/** Where the user is in the journey from picking a file to arriving. */
enum class Phase { Idle, Loading, Ready, Driving, Arrived }

/** What went wrong, for the one line of text the panel shows. */
enum class Problem { BadFile, NoLocation, NoGps, NavigationStart, Other }

/** The route as the screen summarizes it, plus the line the map draws. */
data class LoadedRoute(
    val name: String?,
    val lengthMeters: Double,
    val turns: Int,
    val line: List<Point>,
)

/**
 * Everything the screen shows except the position. The position changes every second and has
 * its own flow, so a new fix does not rebuild this and redraw the whole screen.
 */
data class UiState(
    val phase: Phase = Phase.Idle,
    val route: LoadedRoute? = null,
    val problem: Problem? = null,
    val voiceMissing: Boolean = false,
    val preferences: Preferences = Preferences(),
)

/** How opening a route file ended. */
internal sealed interface RouteLoad {
    data class Loaded(
        val route: LoadedRoute,
    ) : RouteLoad

    /** The file could not be read, or the core found no line to follow in it. */
    data object BadFile : RouteLoad

    /** The core never started, so no file can be read, whatever it holds. */
    data object Unavailable : RouteLoad
}

/** The state after a file was opened. A failed open keeps the route that was loaded before. */
internal fun UiState.afterRouteLoad(load: RouteLoad): UiState =
    when (load) {
        is RouteLoad.Loaded -> copy(phase = Phase.Ready, route = load.route, problem = null)
        RouteLoad.BadFile -> copy(phase = phaseWithoutLoad(), problem = Problem.BadFile)
        RouteLoad.Unavailable -> copy(phase = phaseWithoutLoad(), problem = Problem.Other)
    }

private fun UiState.phaseWithoutLoad(): Phase = if (route == null) Phase.Idle else Phase.Ready

/**
 * The state after the core answered. An answer that comes after the driver stopped belongs to a
 * trip that is over and changes nothing.
 */
internal fun UiState.afterUpdate(update: Update): UiState =
    when {
        phase != Phase.Driving -> this
        CoreEvent.ARRIVED in update.events -> copy(phase = Phase.Arrived)
        else -> this
    }
