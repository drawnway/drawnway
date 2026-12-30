package app.drawnway.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.R
import app.drawnway.RoadAlertKind
import app.drawnway.TollTag
import app.drawnway.core.DriveState
import app.drawnway.core.Sign
import app.drawnway.pointsBack
import app.drawnway.tag
import app.drawnway.tollDetail
import app.drawnway.windowAlert
import kotlinx.coroutines.flow.StateFlow

private val WINDOW_SIGN = 44.dp
private val WINDOW_DIGITS = 30.dp

/** What the window shows of a trip, worked out from the position: one sign and one distance. */
private class WindowView(
    val sign: Sign?,
    val toward: Toward?,
    val meters: Double,
    val warn: Boolean,
)

/**
 * Off the route it is the way back, on a trip straight to a place the way to it, and past the
 * last turn of a route what is left of it.
 */
private fun windowView(
    current: DriveState,
    toPlace: Boolean,
): WindowView {
    val away = current.offRouteByM?.takeIf { current.pointsBack && !toPlace }
    val pointed = toPlace || away != null
    val next = current.next?.takeUnless { pointed }
    return WindowView(
        sign = next?.sign,
        toward =
            current.turnTowardDeg
                ?.toFloat()
                ?.let(::toward)
                ?.takeIf { pointed },
        meters = if (toPlace) current.remainingM else away ?: next?.distanceM ?: current.remainingM,
        warn = away != null,
    )
}

@StringRes
private fun WindowView.named(): Int? = if (warn) R.string.back_to_route else sign?.let(::signLabel) ?: toward?.side?.label

/** What is said where there is no turn and no distance to show. Null when there is. */
@StringRes
private fun insteadOfTurn(
    freeDrive: Boolean,
    noWayToCharger: Boolean,
): Int? =
    when {
        // The name of the drive says why.
        freeDrive -> R.string.just_drive

        noWayToCharger -> R.string.ev_way_yet

        else -> null
    }

/**
 * The trip as it fits in the small window: the sign of what comes next and how far it is.
 * Off the route it is the way back, and on a trip straight to a place the way to it.
 */
@Composable
internal fun FloatingSign(
    drive: StateFlow<DriveState?>,
    toPlace: Boolean,
    @StringRes signalTitle: Int?,
    freeDrive: Boolean,
    /** The way beside the route leads to a charger, not back to the line. */
    toCharger: Boolean,
) {
    val hud = LocalHudColors.current
    val current = drive.collectAsStateWithLifecycle().value
    if (current == null || signalTitle != null) {
        // An old turn and distance are not shown as if the vehicle were still seen.
        FloatingText(stringResource(signalTitle ?: R.string.waiting_for_gps))
        return
    }
    val alert = windowAlert(current)
    if (alert != null) {
        val toll = current.toll?.tag.takeIf { alert.first == RoadAlertKind.Toll }
        FloatingAlert(alert.first, alert.second, toll)
        return
    }
    val instead = insteadOfTurn(freeDrive, toCharger && current.pointsBack)
    if (instead != null) {
        FloatingText(stringResource(instead))
        return
    }
    val view = windowView(current, toPlace)
    val warn = view.warn
    val color = if (warn) hud.onWarning else hud.onSurface
    val distance = rememberDistanceText(view.meters)
    // Heard, the distance alone says nothing of which way: the sign is named before it.
    val spoken = view.named()?.let { "${stringResource(it)}, $distance" } ?: distance
    FloatingDistance(distance, spoken, color, if (warn) hud.warning else hud.surface) { icon ->
        view.toward?.let { TowardArrow(it.arrowDeg, color, icon) }
        view.sign?.let { SignIcon(it, color, icon) }
    }
}

/** What to warn of on the road ahead: its sign as the map draws it, and how far it is. */
@Composable
private fun FloatingAlert(
    kind: RoadAlertKind,
    meters: Double,
    toll: TollTag?,
) {
    val hud = LocalHudColors.current
    val context = LocalContext.current
    val distance = rememberDistanceText(meters)
    val detail = toll?.let { tollDetail(context, it) }
    val spoken = listOfNotNull(stringResource(kind.line, distance), detail).joinToString(", ")
    FloatingDistance(distance, spoken, hud.onSurface, hud.surface, detail) { icon ->
        Image(painterResource(kind.icon), contentDescription = null, modifier = icon)
    }
}

/** One sign and one distance, heard as [spoken]. */
@Composable
private fun FloatingDistance(
    distance: String,
    spoken: String,
    color: Color,
    surface: Color,
    /** A second line under the number, for what has more to say than how far it is. */
    detail: String? = null,
    sign: @Composable (Modifier) -> Unit,
) {
    // The window is small and its number already large: it does not grow with the text size.
    val digits = with(LocalDensity.current) { WINDOW_DIGITS.toSp() }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        modifier =
            Modifier
                .fillMaxSize()
                .background(surface)
                .padding(horizontal = 12.dp)
                .clearAndSetSemantics { contentDescription = spoken },
    ) {
        sign(Modifier.size(WINDOW_SIGN))
        Column {
            Text(distance, color = color, fontSize = digits, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            detail?.let {
                Text(it, color = color, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** A few words in the small window, when there is no turn to show. */
@Composable
internal fun FloatingText(text: String) {
    val hud = LocalHudColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        modifier = Modifier.fillMaxSize().background(hud.surface).padding(horizontal = 12.dp),
    ) {
        Text(
            text,
            color = hud.onSurface,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
