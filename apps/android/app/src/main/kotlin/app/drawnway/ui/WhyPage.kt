package app.drawnway.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.drawnway.R

/** What many map apps do, and what this one does in its place. No other app is named. */
private enum class Difference(
    @param:StringRes val others: Int,
    @param:StringRes val here: Int,
) {
    Way(R.string.why_way_others, R.string.why_way_here),
    Swap(R.string.why_swap_others, R.string.why_swap_here),
    Streets(R.string.why_streets_others, R.string.why_streets_here),
    Ads(R.string.why_ads_others, R.string.why_ads_here),
}

/** The first step of the tour: why this app and not another. The [words] of the step, then one card to a difference. */
@Composable
internal fun WhyPage(words: @Composable () -> Unit) {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
    ) {
        words()
        for (difference in Difference.entries) DifferenceCard(difference)
    }
}

@Composable
private fun DifferenceCard(difference: Difference) {
    val scheme = MaterialTheme.colorScheme
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .background(scheme.surfaceVariant, MaterialTheme.shapes.medium)
                .padding(16.dp)
                // Read as one thing: the second line answers the first.
                .semantics(mergeDescendants = true) {},
    ) {
        Side(R.drawable.ic_close, difference.others, scheme.onSurfaceVariant, scheme.onSurfaceVariant, MaterialTheme.typography.bodyMedium)
        val strong = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
        Side(R.drawable.ic_check, difference.here, scheme.primary, scheme.onSurface, strong)
    }
}

@Composable
private fun Side(
    @DrawableRes icon: Int,
    @StringRes text: Int,
    tint: Color,
    color: Color,
    style: TextStyle,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(icon), contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        Text(stringResource(text), style = style, color = color)
    }
}
