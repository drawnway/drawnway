package app.drawnway.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.CheckFailure
import app.drawnway.Entered
import app.drawnway.LoadedRoute
import app.drawnway.R
import app.drawnway.RoadActions
import app.drawnway.RouteCheckState
import app.drawnway.RouteVersions
import app.drawnway.UiState
import app.drawnway.VersionStatus
import app.drawnway.canBeChecked
import app.drawnway.core.ProblemKind
import app.drawnway.core.RouteProblem
import app.drawnway.question
import app.drawnway.versionsShown

private val TARGET = 56.dp
private val GAP = 8.dp
private val LIST_HEIGHT = 260.dp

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
)

/** The other rows under an open route, what is always avoided on it, then its check against the map. */
@Composable
internal fun CheckedRouteRows(
    route: LoadedRoute,
    state: UiState,
    roads: RoadActions,
    actions: CheckActions,
) {
    RouteRows(route, state, roads)
    UncheckedNotice(route, state.routeCheck)
    val known = state.routeCheck.of(route)
    val versions = state.versionsShown()
    val entered = (known.problems + versions?.found.orEmpty()).mapNotNullTo(HashSet()) { it.refused }
    val through = listOfNotNull(route.line.firstOrNull()) + route.stops.map { it.point } + route.line.takeLast(1)
    val way = if (route.calculated) through else emptyList()
    AvoidedHereRows(state, way, entered, roads.lift)
    when {
        route.canBeChecked() -> CheckRows(route, known, versions, state.question(), state.preferences.askToRecalculate, actions)

        // A road route follows the map, but may run into what the driver has refused since.
        known.problems.isNotEmpty() -> Found(route, known, actions)
    }
}

@Composable
private fun CheckRows(
    route: LoadedRoute,
    known: RouteCheckState,
    versions: RouteVersions?,
    question: List<RouteProblem>,
    asks: Boolean,
    actions: CheckActions,
) {
    Column(verticalArrangement = Arrangement.spacedBy(GAP), modifier = Modifier.fillMaxWidth()) {
        if (known.busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Said(stringResource(R.string.route_checking))
        } else if (!route.corrected) {
            OutlinedButton(onClick = actions.check, modifier = Modifier.fillMaxWidth().heightIn(min = TARGET)) {
                Text(stringResource(R.string.route_check))
            }
        }
        known.failure?.let { Said(stringResource(it.text()), failed = true) }
        val compared = versions?.status == VersionStatus.Ready || versions?.status == VersionStatus.NoneFound
        if (compared || question.isNotEmpty()) Notes(known) else Found(route, known, actions)
        if (question.isNotEmpty()) {
            Question(question, actions)
        } else if (versions != null) {
            Versions(route.corrected, versions, actions)
        } else if (asks && !route.corrected && known.problems.isNotEmpty()) {
            AskAgainButton(actions)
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
    if (problems.isEmpty()) {
        if (check.roadsChecked) Said(stringResource(R.string.route_check_none))
        return
    }
    StillEntered(problems.filter { it.refused != null }.map { Entered(it.kind, it.road) }.distinct())
    TextButton(onClick = { open = !open }, modifier = Modifier.heightIn(min = TARGET)) {
        Icon(painterResource(R.drawable.ic_warning), null, tint = MaterialTheme.colorScheme.error)
        Text(pluralStringResource(R.plurals.route_check_problems, problems.size, problems.size))
        Icon(painterResource(if (open) R.drawable.ic_up else R.drawable.ic_down), null)
    }
    // Bounded, so that a long list leaves the map and the start button in view.
    if (open) {
        Column(Modifier.heightIn(max = LIST_HEIGHT).verticalScroll(rememberScrollState())) {
            problems.forEach { ProblemRow(it, actions) }
        }
    }
}

@Composable
internal fun ProblemRow(
    problem: RouteProblem,
    actions: CheckActions,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(GAP),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable { actions.focus(problem) }.heightIn(min = TARGET),
    ) {
        Icon(painterResource(R.drawable.ic_warning), null, tint = MaterialTheme.colorScheme.error)
        Column {
            Text(stringResource(problem.kind.text()), style = MaterialTheme.typography.bodyLarge)
            val at = stringResource(R.string.route_check_at, rememberDistanceText(problem.fromM))
            Text(
                listOfNotNull(problem.road, at).joinToString(" · "),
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
    }
