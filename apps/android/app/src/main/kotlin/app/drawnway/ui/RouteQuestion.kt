package app.drawnway.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.CheckFailure
import app.drawnway.R
import app.drawnway.RouteVersions
import app.drawnway.VersionStatus
import app.drawnway.core.ProblemKind
import app.drawnway.core.RouteProblem
import app.drawnway.isForbidden
import app.drawnway.toBeRecalculated

private val TARGET = 56.dp
private val GAP = 8.dp

@Composable
internal fun AskAgainButton(actions: CheckActions) {
    OutlinedButton(onClick = actions.again, modifier = Modifier.fillMaxWidth().heightIn(min = TARGET)) {
        Text(stringResource(R.string.route_version_find))
    }
}

/** The stretches the driver is asked about and the ones picked so far. */
@Stable
internal class Asked(
    val problems: List<RouteProblem>,
    /** The places in [problems] the driver ticked. */
    chosen: MutableState<Set<Int>>,
) {
    var chosen by chosen
    private val must = problems.toBeRecalculated()
    val forbidden = must.isNotEmpty()

    fun isFixed(problem: RouteProblem): Boolean = problem in must

    /** What goes to be recalculated. The forbidden ones always do. */
    val picked: List<RouteProblem>
        get() = problems.filterIndexed { index, problem -> index in chosen || problem in must }

    /** All of them, until the driver picks some. */
    val wanted: List<RouteProblem> get() = picked.ifEmpty { problems }

    val label: Int
        @StringRes get() =
            when (wanted.size) {
                problems.size -> if (problems.size == 1) R.string.recalculate else R.string.recalculate_all
                else -> if (chosen.isEmpty()) R.string.recalculate else R.string.recalculate_chosen
            }
}

/**
 * Asks before anything is changed. With several stretches each has its own choice, but for the
 * forbidden ones: those are always recalculated.
 */
@Composable
internal fun Question(
    asked: Asked,
    actions: CheckActions,
) {
    val problems = asked.problems
    val several = problems.size > 1
    Column(verticalArrangement = Arrangement.spacedBy(GAP), modifier = Modifier.fillMaxWidth()) {
        if (several) {
            Said(pluralStringResource(R.plurals.recalculate_parts, problems.size, problems.size))
            Column(Modifier.listInPanel()) {
                problems.forEachIndexed { index, problem ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        val label = stringResource(R.string.avoided_action_label, stringResource(R.string.recalculate), sentence(problem))
                        Checkbox(
                            checked = index in asked.chosen || asked.isFixed(problem),
                            enabled = !asked.isFixed(problem),
                            onCheckedChange = { on -> asked.chosen = if (on) asked.chosen + index else asked.chosen - index },
                            modifier = Modifier.semantics { contentDescription = label },
                        )
                        ProblemRow(problem, actions)
                    }
                }
            }
        } else {
            val one = problems.single()
            Text(
                sentence(one),
                style = MaterialTheme.typography.bodyLarge,
                modifier =
                    Modifier
                        .clickable(onClickLabel = stringResource(R.string.show_on_map), role = Role.Button) { actions.focus(one) }
                        .heightIn(min = TARGET)
                        .semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (!one.isForbidden) Text(stringResource(R.string.recalculate_part), style = MaterialTheme.typography.titleMedium)
        }
        // With a forbidden one the main button of the panel is the one that recalculates.
        if (!asked.forbidden) {
            val wide = Modifier.fillMaxWidth().heightIn(min = TARGET)
            FilledTonalButton(onClick = { actions.recalculate(asked.wanted) }, modifier = wide) { Text(stringResource(asked.label)) }
            OutlinedButton(onClick = actions.keep, modifier = wide) { Text(stringResource(R.string.keep_my_route)) }
        }
    }
}

/** What is wrong, in a sentence that names the place when it has a name. */
@Composable
private fun sentence(problem: RouteProblem): String {
    val (named, unnamed) =
        when (problem.kind) {
            ProblemKind.REFUSED_STREET -> R.string.ask_street to R.string.ask_street_unnamed

            ProblemKind.REFUSED_SPOT -> R.string.ask_spot to R.string.ask_spot_unnamed

            ProblemKind.REFUSED_AREA -> R.string.ask_area to R.string.ask_area_unnamed

            ProblemKind.WRONG_WAY -> R.string.ask_wrong_way to R.string.ask_wrong_way_unnamed

            ProblemKind.NOT_FOR_CARS -> R.string.ask_not_cars to R.string.ask_not_cars_unnamed

            ProblemKind.NO_ROAD -> R.string.ask_no_road to R.string.ask_no_road_unnamed

            // A turn is at a junction, which has no name of its own.
            ProblemKind.BANNED_TURN -> R.string.ask_banned_turn to R.string.ask_banned_turn

            ProblemKind.CLOSED_NOW -> R.string.ask_closed_now to R.string.ask_closed_now_unnamed

            ProblemKind.LOW_BRIDGE -> R.string.ask_low_bridge to R.string.ask_low_bridge_unnamed

            ProblemKind.NARROW_ROAD -> R.string.ask_narrow to R.string.ask_narrow_unnamed

            ProblemKind.WEAK_ROAD -> R.string.ask_weak to R.string.ask_weak_unnamed
        }
    return placeName(problem.road, problem.refused)?.let { stringResource(named, it) } ?: stringResource(unnamed)
}

/** The corrected version beside the line as drawn, and what each stretch of it goes around. */
@Composable
internal fun Versions(
    corrected: Boolean,
    versions: RouteVersions,
    actions: CheckActions,
) {
    when (versions.status) {
        VersionStatus.Asking -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Said(stringResource(R.string.route_fixing))
        }

        VersionStatus.TooMany -> {
            Said(stringResource(R.string.route_version_too_many), failed = true)
            AskAgainButton(actions)
        }

        VersionStatus.Failed -> {
            Said(stringResource((versions.failure ?: CheckFailure.NotFixed).text()), failed = true)
            AskAgainButton(actions)
        }

        VersionStatus.Ready, VersionStatus.NoneFound -> {
            if (versions.status == VersionStatus.Ready) VersionChoice(corrected, actions)
            Column(Modifier.listInPanel()) {
                val avoided = versions.avoided.takeIf { versions.status == VersionStatus.Ready }.orEmpty()
                ProblemGroup(R.string.route_version_avoids, avoided, actions, solved = true)
                ProblemGroup(R.string.route_version_part, versions.partly, actions)
                ProblemGroup(R.string.route_version_no_way, versions.stillThere, actions)
                ProblemGroup(R.string.route_version_not_asked, versions.notAsked, actions)
            }
        }
    }
}

@Composable
internal fun VersionChoice(
    corrected: Boolean,
    actions: CheckActions,
) {
    Column(Modifier.selectableGroup()) {
        Choice(stringResource(R.string.route_version_corrected), corrected) { actions.show(true) }
        Choice(stringResource(R.string.route_version_drawn), !corrected) { actions.show(false) }
    }
}

@Composable
private fun ProblemGroup(
    @StringRes title: Int,
    problems: List<RouteProblem>,
    actions: CheckActions,
    solved: Boolean = false,
) {
    if (problems.isEmpty()) return
    Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
    problems.forEach { ProblemRow(it, actions, solved) }
}
