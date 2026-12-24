package app.drawnway.ui

import android.app.TimePickerDialog
import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.drawnway.R
import app.drawnway.core.RefusedHours
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.format.TextStyle
import java.util.Calendar
import java.util.Locale

private const val MINUTES_PER_HOUR = 60
private const val ALL_DAYS = 0x7F
private const val NIGHT_FROM = 22 * MINUTES_PER_HOUR
private const val NIGHT_UNTIL = 6 * MINUTES_PER_HOUR

/** What a driver who sets hours most likely wants: every night. */
private val NIGHTS = RefusedHours(ALL_DAYS.toUByte(), NIGHT_FROM.toUShort(), NIGHT_UNTIL.toUShort())

private fun DayOfWeek.bit(): Int = 1 shl (value - 1)

private fun RefusedHours.has(day: DayOfWeek): Boolean = days.toInt() and day.bit() != 0

private fun RefusedHours.toggled(day: DayOfWeek): RefusedHours = copy(days = (days.toInt() xor day.bit()).toUByte())

/** The days of the week from the one it begins on where the driver is. */
internal fun weekFrom(first: DayOfWeek): List<DayOfWeek> = DayOfWeek.entries.indices.map { first.plus(it.toLong()) }

/** The hours in one line: the days, unless it is all of them, and the times. */
@Composable
internal fun hoursText(hours: RefusedHours?): String {
    if (hours == null) return stringResource(R.string.refused_hours_always)
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val times = stringResource(R.string.refused_hours_times, context.clock(hours.from), context.clock(hours.until))
    if (hours.days.toInt() == ALL_DAYS) return times
    val days = weekFrom(firstDay(locale)).filter(hours::has).joinToString { it.getDisplayName(TextStyle.SHORT, locale) }
    return stringResource(R.string.refused_hours_days, days, times)
}

private fun firstDay(locale: Locale): DayOfWeek =
    // Calendar counts from Sunday as one, and has the rules of the region on every Android version.
    DayOfWeek.SATURDAY.plus(Calendar.getInstance(locale).firstDayOfWeek.toLong())

private fun Context.clock(minute: UShort): String {
    val time = Calendar.getInstance()
    time.set(Calendar.HOUR_OF_DAY, minute.toInt() / MINUTES_PER_HOUR)
    time.set(Calendar.MINUTE, minute.toInt() % MINUTES_PER_HOUR)
    return DateFormat.getTimeFormat(this).format(time.time)
}

/** Keeps what was changed while the phone is turned. No numbers stand for always. */
private val HoursSaver =
    listSaver<RefusedHours?, Int>(
        save = { hours -> hours?.let { listOf(it.days.toInt(), it.from.toInt(), it.until.toInt()) }.orEmpty() },
        restore = { (days, from, until) -> RefusedHours(days.toUByte(), from.toUShort(), until.toUShort()) },
    )

/** When a place is avoided. */
@Composable
internal fun RefusedHoursDialog(
    current: RefusedHours?,
    onDismiss: () -> Unit,
    onSave: (RefusedHours?) -> Unit,
) {
    var hours by rememberSaveable(stateSaver = HoursSaver) { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.refused_hours_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SwitchRow(stringResource(R.string.refused_hours_always), hours == null) { always ->
                    hours = if (always) null else current ?: NIGHTS
                }
                hours?.let { set -> HoursFields(set) { hours = it } }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(hours) },
                enabled = hours?.days?.toInt() != 0,
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HoursFields(
    hours: RefusedHours,
    onChange: (RefusedHours) -> Unit,
) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (day in weekFrom(firstDay(locale))) {
            FilterChip(
                selected = hours.has(day),
                onClick = { onChange(hours.toggled(day)) },
                label = { Text(day.getDisplayName(TextStyle.SHORT, locale)) },
                modifier = Modifier.heightIn(min = 48.dp),
            )
        }
    }
    MenuRow(stringResource(R.string.refused_hours_from, context.clock(hours.from))) {
        context.pickMinute(hours.from) { onChange(hours.copy(from = it)) }
    }
    MenuRow(stringResource(R.string.refused_hours_until, context.clock(hours.until))) {
        context.pickMinute(hours.until) { onChange(hours.copy(until = it)) }
    }
}

private fun Context.pickMinute(
    now: UShort,
    onPick: (UShort) -> Unit,
) {
    val time = LocalTime.of(now.toInt() / MINUTES_PER_HOUR, now.toInt() % MINUTES_PER_HOUR)
    TimePickerDialog(
        this,
        { _, hour, minute -> onPick((hour * MINUTES_PER_HOUR + minute).toUShort()) },
        time.hour,
        time.minute,
        DateFormat.is24HourFormat(this),
    ).show()
}
