package app.drawnway.ui

import androidx.annotation.StringRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.drawnway.R
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay

private const val SCENE_MS = 3_600

/** Time to read the end of a scene before the next one. */
private const val REST_MS = 1_400L
private val STAGE_MAX_WIDTH = 480.dp
private val STAGE_LEAST_WIDTH = 200.dp

/** What the names over the maps and the words under them take. */
private val STAGE_WORDS_HEIGHT = 80.dp

/** What many map apps do, and what this one does in its place. No other app is named. */
internal enum class Difference(
    @param:StringRes val others: Int,
    @param:StringRes val here: Int,
) {
    Way(R.string.why_way_others, R.string.why_way_here),
    Swap(R.string.why_swap_others, R.string.why_swap_here),
    Wider(R.string.why_wider_others, R.string.why_wider_here),
    MoreWays(R.string.why_more_others, R.string.why_more_here),
    Streets(R.string.why_streets_others, R.string.why_streets_here),
    Ads(R.string.why_ads_others, R.string.why_ads_here),
}

/** The one played after [this], or null when the play stops: at the last one, and once the driver picked one. */
internal fun Difference.next(picked: Boolean): Difference? = if (picked) null else Difference.entries.getOrNull(ordinal + 1)

/**
 * The first step of the tour: why this app and not another. The [words] of the step, then the two side by side, on the
 * same streets at the same time. The differences play one after the other, and a tap on one plays it again.
 */
@Composable
internal fun WhyPage(
    active: Boolean,
    words: @Composable () -> Unit,
) {
    var shown by rememberSaveable { mutableStateOf(Difference.Way) }
    var picked by rememberSaveable { mutableStateOf(false) }
    var taps by remember { mutableIntStateOf(0) }
    val play = remember { Animatable(0f) }
    LaunchedEffect(active, shown, taps) {
        if (!active) return@LaunchedEffect
        play.snapTo(0f)
        play.animateTo(1f, tween(SCENE_MS, easing = LinearEasing))
        // With animations off each scene is seen only at its end, and it is the driver who goes through them.
        if (currentCoroutineContext()[MotionDurationScale]?.scaleFactor == 0f) return@LaunchedEffect
        delay(REST_MS)
        shown.next(picked)?.let { shown = it }
    }
    val pick: (Difference) -> Unit = { difference ->
        picked = true
        shown = difference
        taps += 1
    }
    val stage = @Composable { modifier: Modifier -> Stage(shown, play::value, modifier) { pick(shown) } }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth > maxHeight) {
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                // As wide as leaves the maps whole on a screen this low.
                val sides = (this@BoxWithConstraints.maxHeight - STAGE_WORDS_HEIGHT) * SIDE_RATIO * 2
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                ) {
                    stage(Modifier.widthIn(max = sides.coerceIn(STAGE_LEAST_WIDTH, STAGE_MAX_WIDTH)))
                }
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
                ) {
                    words()
                    Differences(shown, pick)
                }
            }
        } else {
            Column(
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            ) {
                words()
                stage(Modifier.widthIn(max = STAGE_MAX_WIDTH))
                Differences(shown, pick)
            }
        }
    }
}

/** The two maps side by side, and under them what the others do. What this app does is in the list. */
@Composable
private fun Stage(
    shown: Difference,
    part: () -> Float,
    modifier: Modifier,
    onReplay: () -> Unit,
) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = modifier) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.clickable(onClick = onReplay)) {
            Side(stringResource(R.string.why_others), quiet, Color.Transparent, Modifier.weight(1f)) {
                DifferenceScene(shown, others = true, artColors(), part, it)
            }
            val own = MaterialTheme.colorScheme.primary
            Side(stringResource(R.string.app_name), own, own, Modifier.weight(1f)) {
                DifferenceScene(shown, others = false, artColors(), part, it)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(painterResource(R.drawable.ic_close), contentDescription = null, tint = quiet, modifier = Modifier.size(20.dp))
            // Room for the longest, so the list does not jump from one to the next.
            Text(stringResource(shown.others), style = MaterialTheme.typography.bodyMedium, color = quiet, minLines = 2)
        }
    }
}

@Composable
private fun Side(
    name: String,
    color: Color,
    border: Color,
    modifier: Modifier,
    scene: @Composable (Modifier) -> Unit,
) {
    val shape = MaterialTheme.shapes.medium
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = modifier) {
        Text(name, style = MaterialTheme.typography.titleSmall, color = color)
        scene(
            Modifier
                .fillMaxWidth()
                .aspectRatio(SIDE_RATIO)
                .clip(shape)
                .background(MaterialTheme.colorScheme.background)
                .border(2.dp, border, shape),
        )
    }
}

/** What this app does, all of it in words. The one on the stage is marked. */
@Composable
private fun Differences(
    shown: Difference,
    onPick: (Difference) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth().selectableGroup()) {
        for (difference in Difference.entries) {
            val on = difference == shown
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.medium)
                        .background(if (on) scheme.secondaryContainer else Color.Transparent)
                        .selectable(selected = on, role = Role.RadioButton) { onPick(difference) }
                        .heightIn(min = 52.dp)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                val color = if (on) scheme.onSecondaryContainer else scheme.onSurface
                val tint = if (on) color else scheme.primary
                Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
                Text(
                    stringResource(difference.here),
                    style = MaterialTheme.typography.bodyLarge,
                    color = color,
                )
            }
        }
    }
}
