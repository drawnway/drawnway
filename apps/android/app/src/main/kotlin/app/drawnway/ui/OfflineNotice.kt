package app.drawnway.ui

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.R
import app.drawnway.isOnline
import kotlinx.coroutines.delay

/** How long the callback has to answer. With no network at all it never does. */
private const val ANSWERS_WITHIN_MS = 3_000L

/** Whether there is internet, followed while the screen that asks is shown. */
@Composable
internal fun rememberOnline(): State<Boolean> {
    val context = LocalContext.current
    return produceState(true, context) {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return@produceState
        val follow =
            object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(
                    network: Network,
                    capabilities: NetworkCapabilities,
                ) {
                    value = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                }

                override fun onLost(network: Network) {
                    value = false
                }
            }
        manager.registerDefaultNetworkCallback(follow)
        try {
            delay(ANSWERS_WITHIN_MS)
            value = context.isOnline()
            awaitDispose { }
        } finally {
            manager.unregisterNetworkCallback(follow)
        }
    }
}

/** With no internet, what still works and what does not. [regions] says a region is on the phone. */
@Composable
internal fun OfflineNotice(regions: Boolean) {
    val online = rememberOnline()
    if (online.value) return
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp).semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_set_offline), contentDescription = null, modifier = Modifier.size(24.dp))
            Text(
                stringResource(if (regions) R.string.offline_with_region else R.string.offline_without_region),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
    }
}
