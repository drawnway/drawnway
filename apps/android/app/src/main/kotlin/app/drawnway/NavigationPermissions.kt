package app.drawnway

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource

internal enum class NavigationPermission {
    Location,
    Notifications,
}

internal fun nextPermission(
    preciseLocation: Boolean,
    offerNotifications: Boolean,
): NavigationPermission? =
    when {
        !preciseLocation -> NavigationPermission.Location
        offerNotifications -> NavigationPermission.Notifications
        else -> null
    }

@Composable
internal fun ComponentActivity.navigationStartAction(service: NavigationService): () -> Unit {
    val context = LocalContext.current
    val store = remember(context) { PreferenceStore(context) }
    var disclosure by rememberSaveable { mutableStateOf<NavigationPermission?>(null) }

    var issue by rememberSaveable { mutableStateOf<LocationIssue?>(null) }

    val advance = {
        if (service.session.state.value.phase
                .canStart(service.session.freeNext)
        ) {
            issue = locationIssue(service.session, store)
            if (issue == null) {
                disclosure =
                    nextPermission(
                        preciseLocation = service.session.hasLocationPermission(),
                        offerNotifications = context.shouldOfferNotifications(store),
                    )
                if (disclosure == null) service.requestStart()
            }
        }
    }
    val location =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            if (service.session.hasLocationPermission()) {
                advance()
            } else {
                issue = locationIssue(service.session, store, refused = grants[Manifest.permission.ACCESS_FINE_LOCATION] == false)
                if (issue == null) service.session.startFailed(Problem.NoLocation)
            }
        }
    val notifications =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            advance()
        }

    disclosure?.let { permission ->
        NavigationDisclosure(
            permission,
            onDismiss = { disclosure = null },
            requestLocation = {
                location.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
            },
            handleNotifications = { request ->
                store.markNotificationOfferHandled()
                if (request && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    advance()
                }
            },
            skipLocation = { service.session.startFailed(Problem.NoLocation) },
        )
    }
    LocationSettingsDialog(issue, onDismiss = { issue = null }, onReturn = advance)
    return advance
}

/**
 * [action], after asking where the driver is if the app may not know it yet, as on a fresh
 * install. Refused, the action still runs and says what it is missing.
 */
@Composable
internal fun askingLocationFirst(action: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val latest by rememberUpdatedState(action)
    var explaining by rememberSaveable { mutableStateOf(false) }
    val location = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { latest() }
    if (explaining) {
        AlertDialog(
            onDismissRequest = { explaining = false },
            title = { Text(stringResource(R.string.permission_location_title)) },
            text = { Text(stringResource(R.string.permission_route_body)) },
            confirmButton = {
                TextButton(onClick = {
                    explaining = false
                    location.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
                }) { Text(stringResource(R.string.permission_continue)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    explaining = false
                    latest()
                }) { Text(stringResource(R.string.permission_not_now)) }
            },
        )
    }
    return { if (context.mayLocate()) latest() else explaining = true }
}

private fun Context.mayLocate(): Boolean =
    checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

private fun Context.shouldOfferNotifications(store: PreferenceStore): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        !store.notificationOfferHandled() &&
        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

@Composable
private fun NavigationDisclosure(
    permission: NavigationPermission,
    onDismiss: () -> Unit,
    requestLocation: () -> Unit,
    handleNotifications: (Boolean) -> Unit,
    skipLocation: () -> Unit,
) {
    PermissionDisclosure(
        permission,
        onContinue = {
            onDismiss()
            if (permission == NavigationPermission.Location) requestLocation() else handleNotifications(true)
        },
        onSkip = {
            onDismiss()
            if (permission == NavigationPermission.Location) skipLocation() else handleNotifications(false)
        },
        onDismiss = onDismiss,
    )
}

@Composable
private fun PermissionDisclosure(
    permission: NavigationPermission,
    onContinue: () -> Unit,
    onSkip: () -> Unit,
    onDismiss: () -> Unit,
) {
    val location = permission == NavigationPermission.Location
    val title = if (location) R.string.permission_location_title else R.string.permission_notifications_title
    val body = if (location) R.string.permission_location_body else R.string.permission_notifications_body
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = { Text(stringResource(body)) },
        confirmButton = {
            TextButton(onClick = onContinue) { Text(stringResource(R.string.permission_continue)) }
        },
        dismissButton = {
            TextButton(onClick = onSkip) {
                Text(stringResource(if (location) R.string.permission_not_now else R.string.permission_drive_without))
            }
        },
    )
}
