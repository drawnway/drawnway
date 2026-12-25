package app.drawnway.ui

import android.content.Context
import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.drawnway.Preferences
import app.drawnway.R
import app.drawnway.region.RegionRow
import app.drawnway.region.downloadBytes
import app.drawnway.region.missing
import app.drawnway.region.wanted
import java.util.Locale

/** The other regions of a country, shown when asked for, and the country as a whole. */
@Composable
internal fun CountryRows(
    country: String,
    rows: List<RegionRow>,
    all: List<RegionRow>,
    preferences: Preferences,
    actions: RegionActions,
    line: @Composable (RegionRow) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val name = countryName(country, LocalLocale.current.platformLocale)
    WholeCountryRow(name, all.missing(country), preferences) {
        actions.downloadAll(country, preferences.regionsOnWifi, preferences.regionsWithMap)
    }
    MenuRow(stringResource(if (open) R.string.regions_less else R.string.regions_more, name, rows.size)) { open = !open }
    if (open) for (row in rows) key(row.entry.id) { line(row) }
}

/** Brings the whole country, after saying how much that is. */
@Composable
private fun WholeCountryRow(
    name: String,
    missing: List<RegionRow>,
    preferences: Preferences,
    onDownload: () -> Unit,
) {
    if (missing.size < 2) return
    val context = LocalContext.current
    var asking by remember { mutableStateOf(false) }
    val wanted = missing.map { it.entry.wanted(preferences.regionsWithMap) }
    val total = Formatter.formatShortFileSize(context, wanted.sumOf { it.downloadBytes() })
    MenuRow(stringResource(R.string.regions_all, name, total)) { asking = true }
    if (!asking) return
    val needed = wanted.sumOf { entry -> entry.files.sumOf { it.unpacked.toLong() } }
    val fits = needed <= context.filesDir.usableSpace
    val unpacked = Formatter.formatShortFileSize(context, needed)
    AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text(stringResource(R.string.regions_all, name, total)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.regions_all_ask, missing.size, unpacked, freeSpace(context)))
                if (!fits) Said(stringResource(R.string.region_space, unpacked), failed = true)
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    asking = false
                    onDownload()
                },
                enabled = fits,
            ) { Text(stringResource(R.string.region_download)) }
        },
        dismissButton = { TextButton(onClick = { asking = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

private fun freeSpace(context: Context): String = Formatter.formatShortFileSize(context, context.filesDir.usableSpace)

/** Empty for a region whose country is not known. */
private fun countryName(
    code: String,
    locale: Locale,
): String =
    Locale
        .Builder()
        .setRegion(code)
        .build()
        .getDisplayCountry(locale)
