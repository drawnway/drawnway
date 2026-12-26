package app.drawnway.car

import android.content.Context
import android.graphics.Rect
import android.os.LocaleList
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.AlertLine
import app.drawnway.BuildConfig
import app.drawnway.DriveSession
import app.drawnway.Phase
import app.drawnway.ThemeChoice
import app.drawnway.UiState
import app.drawnway.blockedLines
import app.drawnway.otherLines
import app.drawnway.pointsOnMap
import app.drawnway.problemsOnMap
import app.drawnway.shownLine
import app.drawnway.tollDetail
import app.drawnway.ui.DrawnwayTheme
import app.drawnway.ui.FollowChoice
import app.drawnway.ui.LocalMapOnTexture
import app.drawnway.ui.LocalWayBack
import app.drawnway.ui.MapPane
import app.drawnway.ui.PlaceTarget
import app.drawnway.withLocales
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** How the surface of the car is to be drawn on. */
internal data class CarMapView(
    val width: Int,
    /** The part no template covers, in pixels. Empty until the host says. */
    val visible: Rect,
    val dark: Boolean,
    /** Zoom levels added with the buttons. */
    val closer: Int,
)

/** The map of the phone, with its route, vehicle and road marks. It shows state and decides nothing. */
@Composable
internal fun CarMap(
    session: DriveSession,
    view: CarMapView,
) {
    val state by session.state.collectAsStateWithLifecycle()
    val preferences = state.preferences
    val dark =
        when (preferences.theme) {
            ThemeChoice.Light -> false
            ThemeChoice.Dark -> true
            else -> view.dark
        }
    DrawnwayTheme(dark = dark, clearColors = preferences.clearColors) {
        CompositionLocalProvider(LocalMapOnTexture provides true, LocalWayBack provides session.wayBack.shown) {
            Box(Modifier.fillMaxSize()) {
                val fromRight = LocalLayoutDirection.current == LayoutDirection.Rtl
                val coveredPx =
                    when {
                        view.visible.isEmpty -> 0
                        fromRight -> view.width - view.visible.right
                        else -> view.visible.left
                    }
                val covered = with(LocalDensity.current) { coveredPx.coerceAtLeast(0).toDp() }
                MapPane(
                    styleUrl = if (dark) BuildConfig.MAP_STYLE_NIGHT else BuildConfig.MAP_STYLE_DAY,
                    line = state.shownLine(),
                    along = state.route?.along.orEmpty(),
                    drive = session.drive,
                    blind = state.signalLost,
                    look = preferences.look,
                    modifier = Modifier.fillMaxSize(),
                    places = state.pointsOnMap(),
                    place = carTarget(state),
                    marks = state.roadMarks,
                    saving = preferences.saveBattery,
                    follow =
                        FollowChoice(
                            northUp = preferences.northUp,
                            closer = preferences.zoom.levels + view.closer,
                            buildings = preferences.buildings,
                            flat = preferences.flatMap,
                        ),
                    coveredStart = covered,
                    framedStart = covered,
                    roadName = preferences.roadName,
                )
                CarAlert(session, view.visible, coveredPx)
            }
        }
    }
}

private fun carTarget(state: UiState): PlaceTarget =
    PlaceTarget(
        atRest = state.phase == Phase.Idle && state.route == null && state.place == null,
        toward = state.route?.toPlace?.takeIf { state.phase == Phase.Driving },
        others = state.plan.otherLines(),
        problems = state.problemsOnMap(),
        looking = state.plan.lookedAt != null,
        blocked = state.plan.blockedLines(),
    )

/** The camera or rough stretch ahead, on the part of the map no template covers. */
@Composable
private fun BoxScope.CarAlert(
    session: DriveSession,
    visible: Rect,
    coveredPx: Int,
) {
    val alerts =
        remember(session) {
            combine(session.state, session.drive) { state, fix -> carAlert(state, fix)?.let { it to state.preferences.language } }
                .distinctUntilChanged()
        }
    val alert by alerts.collectAsStateWithLifecycle(null)
    val (line, language) = alert ?: return
    val context = LocalContext.current
    val words = remember(context, language) { language?.let { context.withLocales(LocaleList.forLanguageTags(it.tag)) } ?: context }
    val density = LocalDensity.current
    val top = with(density) { visible.top.coerceAtLeast(0).toDp() }
    val start = with(density) { coveredPx.coerceAtLeast(0).toDp() }
    Surface(
        color = MaterialTheme.colorScheme.inverseSurface,
        shape = MaterialTheme.shapes.medium,
        modifier =
            Modifier
                .align(Alignment.TopCenter)
                .padding(start = start, top = top)
                .padding(8.dp),
    ) {
        Text(alertText(words, line), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(12.dp))
    }
}

private fun alertText(
    words: Context,
    line: AlertLine,
): String {
    val said = line.distance?.let { words.getString(line.text, written(words, it)) } ?: words.getString(line.text)
    return line.toll?.let { "$said\n${tollDetail(words, it)}" } ?: said
}
