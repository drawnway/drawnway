package app.drawnway.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.CheckFailure
import app.drawnway.Entered
import app.drawnway.LoadedRoute
import app.drawnway.PlateZone
import app.drawnway.R
import app.drawnway.RoadActions
import app.drawnway.RouteCheckState
import app.drawnway.RouteVersions
import app.drawnway.UiState
import app.drawnway.VersionStatus
import app.drawnway.canGoAroundZones
import app.drawnway.core.ProblemKind
import app.drawnway.core.RouteCheck
import app.drawnway.core.RouteProblem
import app.drawnway.isAskedAbout
import app.drawnway.versionsShown

private val TARGET = 56.dp
private val GAP = 8.dp

/** What the driver can ask about the roads under a route. */
class CheckActions(
    val check: () -> Unit,
    /** The driver's yes: recalculate these stretches. */
    val recalculate: (List<RouteProblem>) -> Unit,
    /** The driver keeps the route as drawn. */
    val keep: () -> Unit,
    /** Brings the question back. */
    val again: () -> Unit,
    /** Chooses the corrected version, or the line as drawn. */
    val show: (Boolean) -> Unit,
    /** Shows a problem on the map. */
    val focus: (RouteProblem) -> Unit,
    /** Asks for a way around a zone the plate may not enter. */
    val aroundZone: (PlateZone) -> Unit = {},
)

/** The other rows under an open route, its check against the map, then what is always avoided on it. */
@Composable
internal fun CheckedRouteRows(
    route: LoadedRoute,
    state: UiState,
    asked: Asked,
    roads: RoadActions,
    actions: CheckActions,
) {
    RouteRows(route, state, roads, actions.aroundZone.takeIf { state.canGoAroundZones() })
    UncheckedNotice(route, state.routeCheck)
    val known = state.routeCheck.of(route)
    val versions = state.versionsShown()
    val entered = (known.problems + versions?.found.orEmpty()).mapNotNullTo(HashSet()) { it.refused }
    val through = listOfNotNull(route.line.firstOrNull()) + route.stops.map { it.point } + route.line.takeLast(1)
    val way = if (route.calculated) through else emptyList()
    when {
        known.isAskedAbout(route) || versions != null -> {
            CheckRows(
                route,
                known,
                versions,
                asked,
                state.preferences.askToRecalculate,
                actions,
            )
        }

        // A road route follows the map, but may run into what the driver has refused since.
        known.problems.isNotEmpty() || !known.check?.closingUnread.isNullOrEmpty() -> {
            Found(route, known, actions)
        }
    }
    AvoidedHereRows(state, way, entered, roads.lift)
    if (route.calculated) {
        AvoidCostRow(state.plan.avoidCost)
    }
}

@Composable
private fun CheckRows(
    route: LoadedRoute,
    known: RouteCheckState,
    versions: RouteVersions?,
    asked: Asked,
    asks: Boolean,
    actions: CheckActions,
) {
    val question = asked.problems
    val asking = versions?.status == VersionStatus.Asking
    Column(verticalArrangement = Arrangement.spacedBy(GAP), modifier = Modifier.fillMaxWidth()) {
        if (known.busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Said(stringResource(R.string.route_checking))
        } else if (!route.corrected && question.isEmpty() && versions == null) {
            OutlinedButton(onClick = actions.check, modifier = Modifier.fillMaxWidth().heightIn(min = TARGET)) {
                Text(stringResource(R.string.route_check))
            }
        }
        known.failure?.let { Said(stringResource(it.text()), failed = true) }
        if (question.isNotEmpty()) {
            Question(asked, actions)
        } else if (versions != null) {
            Versions(route.corrected, versions, actions)
        } else if (route.corrected) {
            // Always said, and the driver's own line is always one tap away.
            VersionChoice(corrected = true, actions)
        } else if (asks && known.problems.isNotEmpty()) {
            AskAgainButton(actions)
        }
        // After the choice: what it is about is read once the choice is in view.
        if (asking || versions?.compared == true || question.isNotEmpty()) {
            Notes(known)
            MapNotes(known)
        } else {
            Found(route, known, actions)
        }
    }
}

/** A line of text a screen reader says when it appears. */
@Composable
internal fun Said(
    text: String,
    failed: Boolean = false,
) {
    Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** What the check could not look at. */
@Composable
private fun Notes(known: RouteCheckState) {
    val check = known.check ?: return
    if (!check.roadsChecked) Said(stringResource(R.string.route_check_no_roads))
    if (check.roadsChecked && check.checkedM < check.totalM) {
        Said(stringResource(R.string.route_check_partial, rememberDistanceText(check.checkedM), rememberDistanceText(check.totalM)))
    }
    if (check.roadsChecked && !check.oneWaysChecked) Said(stringResource(R.string.route_check_one_ways))
}

/** What the map does not tell, so that no warning is never taken to mean all is well. */
@Composable
private fun MapNotes(known: RouteCheckState) {
    val check = known.check ?: return
    if (!check.turnsChecked) Said(stringResource(R.string.route_check_turns))
    if (!check.hoursChecked) Said(stringResource(R.string.route_check_hours))
    if (known.sized) {
        Said(stringResource(if (check.sizeChecked) R.string.route_check_size_partly else R.string.route_check_size))
    }
    val bridges = check.unmeasuredBridges.toInt()
    if (bridges > 0) Said(pluralStringResource(R.plurals.route_check_bridges, bridges, bridges))
    val timed = check.timedTurns.toInt()
    if (check.closingLater.isNotEmpty()) Said(stringResource(R.string.route_check_closing_later, check.closingLater.joinToString()))
    Unread(check)
    if (timed > 0) Said(pluralStringResource(R.plurals.route_check_timed_turns, timed, timed))
}

/** The streets that may be closed now for all the app knows. */
@Composable
private fun Unread(check: RouteCheck) {
    if (check.closingUnread.isNotEmpty()) Said(stringResource(R.string.route_check_closing_unread, check.closingUnread.joinToString()))
}

@Composable
private fun Found(
    route: LoadedRoute,
    known: RouteCheckState,
    actions: CheckActions,
) {
    val check = known.check ?: return
    val problems = known.problems
    var open by rememberSaveable(route.id) { mutableStateOf(false) }
    Notes(known)
    // A road route follows the map's own turns and limits.
    if (route.calculated) Unread(check) else MapNotes(known)
    if (problems.isEmpty()) {
        if (check.roadsChecked) {
            // All is well only where all was looked at.
            val whole = check.closingUnread.isEmpty() && (route.calculated || (check.turnsChecked && check.hoursChecked))
            Said(stringResource(if (whole) R.string.route_check_none else R.string.route_check_none_partly))
        }
        return
    }
    StillEntered(problems.filter { it.refused != null }.map { Entered(it.kind, it.road, it.refused) }.distinct())
    TextButton(onClick = { open = !open }, modifier = Modifier.heightIn(min = TARGET)) {
        Icon(painterResource(R.drawable.ic_warning), null, tint = MaterialTheme.colorScheme.error)
        Text(pluralStringResource(R.plurals.route_check_problems, problems.size, problems.size))
        Icon(painterResource(if (open) R.drawable.ic_up else R.drawable.ic_down), null)
    }
    if (open) {
        Column(Modifier.listInPanel()) {
            problems.forEach { ProblemRow(it, actions) }
        }
    }
}

@Composable
internal fun ProblemRow(
    problem: RouteProblem,
    actions: CheckActions,
    solved: Boolean = false,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(GAP),
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = stringResource(R.string.show_on_map), role = Role.Button) { actions.focus(problem) }
                .heightIn(min = TARGET),
    ) {
        if (solved) {
            Icon(painterResource(R.drawable.ic_check), null, tint = MaterialTheme.colorScheme.primary)
        } else {
            Icon(painterResource(R.drawable.ic_warning), null, tint = MaterialTheme.colorScheme.error)
        }
        // The heading of what was gone around tells the rest: what is there is no longer on the way.
        val place = placeName(problem.road, problem.refused)
        val name = place.takeIf { solved }
        Column {
            Text(name ?: stringResource(problem.kind.text()), style = MaterialTheme.typography.bodyLarge)
            val at = stringResource(R.string.route_check_at, rememberDistanceText(problem.fromM))
            Text(
                listOfNotNull(place.takeIf { name == null }, at).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun ProblemKind.text(): Int =
    when (this) {
        ProblemKind.NO_ROAD -> R.string.route_check_no_road
        ProblemKind.WRONG_WAY -> R.string.route_check_wrong_way
        ProblemKind.NOT_FOR_CARS -> R.string.route_check_not_cars
        ProblemKind.BANNED_TURN -> R.string.route_check_banned_turn
        ProblemKind.CLOSED_NOW -> R.string.route_check_closed_now
        ProblemKind.LOW_BRIDGE -> R.string.route_check_low_bridge
        ProblemKind.NARROW_ROAD -> R.string.route_check_narrow
        ProblemKind.WEAK_ROAD -> R.string.route_check_weak
        ProblemKind.REFUSED_STREET -> R.string.route_check_refused_street
        ProblemKind.REFUSED_SPOT -> R.string.route_check_refused_spot
        ProblemKind.REFUSED_AREA -> R.string.route_check_refused_area
    }

internal fun CheckFailure.text(): Int =
    when (this) {
        CheckFailure.Offline -> R.string.route_check_offline
        CheckFailure.Unreachable -> R.string.route_check_unreachable
        CheckFailure.Refused -> R.string.route_check_refused
        CheckFailure.ServerError -> R.string.route_check_server_error
        CheckFailure.NotChecked -> R.string.route_check_failed
        CheckFailure.NotFixed -> R.string.route_fix_failed
        CheckFailure.InsideZone -> R.string.error_inside_zone
        CheckFailure.ZoneNeedsRegion -> R.string.error_zone_needs_region
    }
