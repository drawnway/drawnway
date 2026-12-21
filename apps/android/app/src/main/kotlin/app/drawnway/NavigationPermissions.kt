package app.drawnway

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
internal fun navigationStartAction(service: NavigationService): () -> Unit {
    val context = LocalContext.current
    val store = remember(context) { PreferenceStore(context) }
    var disclosure by rememberSaveable { mutableStateOf<NavigationPermission?>(null) }

    val advance = {
        disclosure =
            nextPermission(
                preciseLocation = service.session.hasLocationPermission(),
                offerNotifications =
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        !store.notificationOfferHandled() &&
                        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED,
            )
        if (disclosure == null) service.requestStart()
    }
    val location =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (service.session.hasLocationPermission()) advance() else service.session.startFailed(Problem.NoLocation)
        }
    val notifications =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            service.requestStart()
        }

    disclosure?.let { permission ->
        PermissionDisclosure(
            permission = permission,
            onContinue = {
                disclosure = null
                when (permission) {
                    NavigationPermission.Location -> {
                        location.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
                    }

                    NavigationPermission.Notifications -> {
                        store.markNotificationOfferHandled()
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                }
            },
            onSkip = {
                disclosure = null
                when (permission) {
                    NavigationPermission.Location -> {
                        service.session.startFailed(Problem.NoLocation)
                    }

                    NavigationPermission.Notifications -> {
                        store.markNotificationOfferHandled()
                        service.requestStart()
                    }
                }
            },
            onDismiss = { disclosure = null },
        )
    }
    return advance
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
