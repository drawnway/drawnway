package app.drawnway.ui

import android.Manifest
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.core.app.NotificationManagerCompat
import app.drawnway.MAX_DRIVE_SECONDS
import app.drawnway.MAX_PLANS
import app.drawnway.PlanTarget
import app.drawnway.PlannedDrive
import app.drawnway.R
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

private const val SECONDS_PER_MINUTE = 60L
private const val HOUR_MS = 3_600_000L

/** A drive being planned: where to, and the time it starts from in the form. */
internal data class PlanDraft(
    val target: PlanTarget,
    val timeMillis: Long? = null,
)

/** A column that scrolls, for the content of a dialog. */
@Composable
internal fun ScrollingColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState()), content = content)
}

/** The minutes typed as the seconds of a drive. Null when they are not a length of drive. */
internal fun driveSecondsOf(typed: String): Long? =
    typed
        .trim()
        .toLongOrNull()
        ?.takeIf { it in 1..MAX_DRIVE_SECONDS / SECONDS_PER_MINUTE }
        ?.times(SECONDS_PER_MINUTE)

/** What the form of a plan holds while it is filled in. */
private class PlanForm(
    draft: PlanDraft,
) {
    val target = draft.target
    var arrive by mutableStateOf(true)
    var time by mutableLongStateOf(draft.timeMillis ?: (System.currentTimeMillis() + HOUR_MS))
    var minutes by mutableStateOf(target.driveSeconds?.let(::minutesOf).orEmpty())

    /** The time to leave that was asked for is over. */
    var passed by mutableStateOf(false)

    /** It could not be written, or there are as many as are kept. */
    var refused by mutableStateOf(false)

    /** It is kept, and the phone will not tell of it: notifications are off. */
    var silent by mutableStateOf(false)

    /** The length of the drive, which only a time to arrive needs. Null when it is still to be typed. */
    val driveSeconds: Long? get() = driveSecondsOf(minutes) ?: 0L.takeUnless { arrive }

    fun plan(): PlannedDrive =
        PlannedDrive(UUID.randomUUID().toString(), target.title, time, arrive, driveSeconds ?: 0L, target.point, target.routeId)
}

private fun minutesOf(seconds: Long): String = (seconds / SECONDS_PER_MINUTE).coerceAtLeast(1).toString()

/** Asks when to arrive or leave, and how long the drive takes, then keeps the plan. */
@Composable
internal fun PlanDialog(
    draft: PlanDraft,
    actions: PlannedActions,
    onClose: () -> Unit,
) {
    val form = remember(draft) { PlanForm(draft) }
    // Only a place has its drive asked: a saved route has an estimate already.
    LaunchedEffect(form) {
        val point = form.target.point ?: return@LaunchedEffect
        val seconds = actions.driveSeconds(point) ?: return@LaunchedEffect
        if (form.minutes.isEmpty()) form.minutes = minutesOf(seconds)
    }
    val notices =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
            if (allowed) onClose() else form.silent = true
        }
    if (form.silent) return NoNotice(onClose)
    val context = LocalContext.current
    val save = {
        val plan = form.plan()
        if (plan.leaveAtMillis <= System.currentTimeMillis()) {
            form.passed = true
        } else if (!actions.add(plan)) {
            form.refused = true
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Answered at once when it was allowed before.
            notices.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else if (NotificationManagerCompat.from(context).areNotificationsEnabled()) {
            onClose()
        } else {
            form.silent = true
        }
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(form.target.title) },
        text = { PlanFields(form) },
        confirmButton = { TextButton(onClick = save, enabled = form.driveSeconds != null) { Text(stringResource(R.string.planned_save)) } },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.cancel)) } },
    )
}

/** The plan is kept, and nothing will be said when it is time: notifications are off for the app. */
@Composable
private fun NoNotice(onClose: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onClose,
        text = { Text(stringResource(R.string.planned_no_notice)) },
        confirmButton = {
            TextButton(
                onClick = {
                    val page = Uri.fromParts("package", context.packageName, null)
                    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, page))
                    onClose()
                },
            ) { Text(stringResource(R.string.open_app_settings)) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
private fun PlanFields(form: PlanForm) {
    ScrollingColumn {
        Column(Modifier.selectableGroup()) {
            Choice(stringResource(R.string.planned_arrive), form.arrive) { form.arrive = true }
            Choice(stringResource(R.string.planned_leave), !form.arrive) { form.arrive = false }
        }
        WhenRow(form.time) {
            form.time = it
            form.passed = false
        }
        if (form.arrive) {
            OutlinedTextField(
                value = form.minutes,
                onValueChange = { form.minutes = it },
                label = { Text(stringResource(R.string.planned_minutes)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        }
        if (form.passed) Text(stringResource(R.string.planned_passed))
        if (form.refused) Text(stringResource(R.string.planned_not_kept, MAX_PLANS))
    }
}

/** The day and the hour, each changed by its own picker of the system. */
@Composable
private fun WhenRow(
    time: Long,
    onChange: (Long) -> Unit,
) {
    val context = LocalContext.current
    MenuRow(DateUtils.formatDateTime(context, time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY)) {
        pickDay(context, time, onChange)
    }
    MenuRow(DateUtils.formatDateTime(context, time, DateUtils.FORMAT_SHOW_TIME)) { pickHour(context, time, onChange) }
}

private fun pickDay(
    context: Context,
    time: Long,
    onChange: (Long) -> Unit,
) {
    val local = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
    DatePickerDialog(
        context,
        { _, year, month, day ->
            onChange(
                local
                    .withDayOfMonth(1)
                    .withYear(year)
                    .withMonth(month + 1)
                    .withDayOfMonth(day)
                    .toInstant()
                    .toEpochMilli(),
            )
        },
        local.year,
        local.monthValue - 1,
        local.dayOfMonth,
    ).show()
}

private fun pickHour(
    context: Context,
    time: Long,
    onChange: (Long) -> Unit,
) {
    val local = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
    TimePickerDialog(
        context,
        { _, hour, minute ->
            onChange(
                local
                    .withHour(hour)
                    .withMinute(minute)
                    .toInstant()
                    .toEpochMilli(),
            )
        },
        local.hour,
        local.minute,
        DateFormat.is24HourFormat(context),
    ).show()
}
