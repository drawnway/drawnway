package app.drawnway.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.drawnway.R

/** Opens the page of this app in the settings of the system, where a refused permission is given back. */
internal fun Context.openAppSettings() {
    try {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    } catch (e: ActivityNotFoundException) {
        Log.w("AppSettings", "The settings of the app are unavailable", e)
    }
}

/** Why a choice does nothing with a permission refused, and the way to give it. */
@Composable
internal fun RefusedPermission(why: String) {
    val context = LocalContext.current
    Note(why, MaterialTheme.colorScheme.error)
    TextButton(onClick = context::openAppSettings, modifier = Modifier.padding(horizontal = 12.dp).heightIn(min = 48.dp)) {
        Text(stringResource(R.string.open_app_settings))
    }
}
