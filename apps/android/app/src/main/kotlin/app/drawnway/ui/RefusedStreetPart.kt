package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.drawnway.R
import app.drawnway.StreetPick
import app.drawnway.StreetPicker
import app.drawnway.StreetProblem

private const val MAX_NUMBER_DIGITS = 6

/** By house number, and in which direction the part is avoided. */
@Composable
internal fun PartChoices(
    picker: StreetPicker,
    pick: StreetPick,
) {
    val street = pick.street ?: return
    if (pick.found != null) {
        val numbers = street.numbers
        if (numbers != null) NumberFields(picker, numbers) else Note(stringResource(R.string.refused_list_no_numbers))
    }
    Column(Modifier.selectableGroup()) {
        Choice(stringResource(R.string.refused_list_both_ways), !pick.oneWay) { picker.oneWay(false) }
        Choice(stringResource(R.string.refused_list_one_way), pick.oneWay) { picker.oneWay(true) }
    }
}

/** What to do next, and the buttons to do it: always in view, over the longest list of choices. */
@Composable
internal fun StreetFooter(
    picker: StreetPicker,
    pick: StreetPick,
    onMarkMiddle: () -> Unit,
) {
    when {
        pick.busy -> Status(stringResource(R.string.place_searching))
        pick.partial -> MarkSteps(pick)
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
    ) {
        if (pick.partial && pick.problem == StreetProblem.Unreachable) {
            OutlinedButton(onClick = picker::again, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.refused_list_try_again))
            }
        } else if (pick.partial) {
            OutlinedButton(onClick = onMarkMiddle, enabled = pick.street != null, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.refused_list_add_middle))
            }
        }
        Button(onClick = picker::save, enabled = pick.canSave, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.save))
        }
    }
}

@Composable
private fun MarkSteps(pick: StreetPick) {
    val problem = pick.problem
    val text =
        when {
            problem is StreetProblem.NoNumber -> stringResource(R.string.refused_list_no_number, problem.number.toString())
            problem == StreetProblem.Unreachable -> stringResource(R.string.refused_list_stretch_unreachable)
            problem != null && pick.found == null -> stringResource(R.string.refused_list_not_one_road)
            problem != null -> stringResource(R.string.refused_list_not_on_street)
            pick.marks.from == null -> stringResource(R.string.refused_list_tap_start)
            pick.marks.to == null -> stringResource(R.string.refused_list_tap_end)
            pick.oneWay -> stringResource(R.string.refused_list_part_drawn)
            else -> stringResource(R.string.refused_list_part_both)
        }
    Status(text, isError = problem != null)
}

@Composable
private fun NumberFields(
    picker: StreetPicker,
    known: UIntRange,
) {
    var from by rememberSaveable { mutableStateOf("") }
    var to by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val first = from.toUIntOrNull()
    val last = to.toUIntOrNull()
    val ready = first != null && last != null
    val mark = {
        if (first != null && last != null) {
            // The keyboard covers the answer.
            focus.clearFocus()
            picker.numbers(first, last)
        }
    }
    Note(stringResource(R.string.refused_list_numbers_known, known.first.toString(), known.last.toString()))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp),
    ) {
        NumberField(from, R.string.refused_list_from, ImeAction.Next, onDone = {}) { from = it }
        NumberField(to, R.string.refused_list_to, ImeAction.Done, onDone = mark) { to = it }
    }
    OutlinedButton(
        onClick = mark,
        enabled = ready,
        modifier = Modifier.padding(horizontal = 24.dp).heightIn(min = 48.dp),
    ) { Text(stringResource(R.string.refused_list_mark_numbers)) }
}

@Composable
private fun NumberField(
    value: String,
    label: Int,
    action: ImeAction,
    onDone: () -> Unit,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { typed -> onChange(typed.filter(Char::isDigit).take(MAX_NUMBER_DIGITS)) },
        label = { Text(stringResource(label)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = action),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        modifier = Modifier.width(128.dp),
    )
}
