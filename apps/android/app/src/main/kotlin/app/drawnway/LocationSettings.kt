package app.drawnway

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri

internal enum class LocationDenial {
    None,
    Retryable,
    Blocked,
}

internal fun LocationDenial.reconcile(
    precise: Boolean,
    showsRationale: Boolean,
    refused: Boolean = false,
): LocationDenial =
    when {
        precise -> LocationDenial.None
        showsRationale -> LocationDenial.Retryable
        !refused -> this
        this == LocationDenial.None -> LocationDenial.Retryable
        else -> LocationDenial.Blocked
    }

internal enum class LocationIssue(
    @StringRes val message: Int,
    @StringRes val settingsLabel: Int,
) {
    Disabled(R.string.location_disabled, R.string.open_location_settings),
    Approximate(R.string.location_approximate, R.string.open_app_settings),
    Blocked(R.string.location_blocked, R.string.open_app_settings),
}

internal fun locationIssue(
    enabled: Boolean,
    precise: Boolean,
    approximate: Boolean,
    blocked: Boolean,
): LocationIssue? =
    when {
        !enabled -> LocationIssue.Disabled
        precise -> null
        approximate -> LocationIssue.Approximate
        blocked -> LocationIssue.Blocked
        else -> null
    }

internal fun Activity.locationIssue(
    session: DriveSession,
    store: PreferenceStore,
    refused: Boolean = false,
): LocationIssue? {
    val precise = session.hasLocationPermission()
    val previous = store.locationDenial
    val denial = previous.reconcile(precise, shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION), refused)
    if (previous != denial) store.locationDenial = denial
    return locationIssue(
        // A demo drive makes its own positions, so it starts with the device location off too.
        enabled = session.demoNext || session.isLocationEnabled(),
        precise = precise,
        approximate = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED,
        blocked = denial == LocationDenial.Blocked,
    )
}

@Composable
internal fun LocationSettingsDialog(
    issue: LocationIssue?,
    onDismiss: () -> Unit,
    onReturn: () -> Unit,
) {
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { onReturn() }
    if (issue == null) return
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(stringResource(issue.message)) },
        confirmButton = {
            TextButton(onClick = {
                val intent =
                    if (issue == LocationIssue.Disabled) {
                        Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                    } else {
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
                    }
                try {
                    settings.launch(intent)
                    onDismiss()
                } catch (failure: ActivityNotFoundException) {
                    Log.w("LocationSettings", "Location settings are unavailable", failure)
                }
            }) { Text(stringResource(issue.settingsLabel)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.permission_not_now)) }
        },
    )
}
