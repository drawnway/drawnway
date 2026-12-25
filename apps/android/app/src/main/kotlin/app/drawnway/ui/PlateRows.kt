package app.drawnway.ui

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.drawnway.LoadedRoute
import app.drawnway.PlateNotice
import app.drawnway.PlateZone
import app.drawnway.R
import app.drawnway.core.Point
import java.util.Date
import java.util.TimeZone

private const val MS_PER_MINUTE = 60_000L

/** Where the plate may not drive on the open route. It only warns: Start stays as it is. */
@Composable
internal fun PlateRows(
    route: LoadedRoute,
    notice: PlateNotice?,
    /** Asks for a way around a zone. Null for a line that is not to be changed, and while one is looked for. */
    around: ((List<Point>) -> Unit)? = null,
) {
    if (notice == null || notice.line != route.line) return
    for (zone in notice.zones) {
        PlateRow(zone)
        if (around != null && zone.outline.isNotEmpty()) {
            OutlinedButton(onClick = { around(zone.outline) }, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                Text(stringResource(R.string.plate_go_around))
            }
        }
    }
    if (notice.outOfDate) {
        Text(
            stringResource(R.string.plate_rules_old),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PlateRow(zone: PlateZone) {
    val words = if (zone.approximate) R.string.plate_blocked_about else R.string.plate_blocked
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) {
        Icon(
            painterResource(R.drawable.ic_warning),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(24.dp),
        )
        Text(
            stringResource(words, zone.name, wallTime(zone.endMin)),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

/**
 * A time of day in the device's 12 or 24 hour form. The minutes are those of the zone's own
 * day, so they are written as they are, whatever time zone the device is in.
 */
@Composable
private fun wallTime(minutes: Int): String {
    val context = LocalContext.current
    val locale = LocalResources.current.configuration.locales[0]
    return remember(minutes, context, locale) {
        val format = DateFormat.getTimeFormat(context)
        format.timeZone = TimeZone.getTimeZone("UTC")
        format.format(Date(minutes * MS_PER_MINUTE))
    }
}
