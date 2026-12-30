package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.Phase
import app.drawnway.UiState
import app.drawnway.askingLocationFirst
import app.drawnway.core.DriveState
import app.drawnway.nav.GpsSight
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * What lies over the top of the map: the cards of a trip, what the GPS and the downloads have to
 * say and the places beside the way. All of it at once does not fit over a phone's map.
 */
@Composable
internal fun OverMap(
    state: UiState,
    drive: StateFlow<DriveState?>,
    panel: PanelActions,
    junction: JunctionState,
    showJunction: Boolean,
    gps: GpsSight,
    modifier: Modifier = Modifier,
) {
    val driving = state.phase == Phase.Driving
    val toPlace = state.route?.toPlace != null
    val electric = panel.trip.electric.view
    val toCharger by remember(electric) { electric.map { it.target != null }.distinctUntilChanged() }.collectAsStateWithLifecycle(false)
    // Beside the menu button outside a trip, and under the banner during one.
    val side = Modifier.padding(horizontal = if (driving) 0.dp else 60.dp)
    RankedColumn(gap = 8.dp, modifier = modifier) {
        if (driving && !state.paused) {
            RankedItem(MapRank.Turn) {
                DriveBanner(drive, panel.trip.repeat, toPlace, junction.takeIf { showJunction }, state.preferences.clearColors, toCharger)
            }
            RankedItem(MapRank.Gps) { GpsNotice(state, gps) }
            RankedItem(MapRank.WayBack) { WayBackOffer(drive, panel.trip.wayBack, toCharger) }
            // Each has a room of its own: an average that does not fit takes no camera away with it.
            RankedItem(MapRank.Alert, Alignment.Start) { PointAlertCard(drive) }
            RankedItem(MapRank.Zone, Alignment.Start) { ZoneAlertCard(drive) }
            RankedItem(MapRank.Advice, Alignment.Start) { AdviceCard(drive) }
        } else {
            RankedItem(MapRank.Gps) { GpsNotice(state, gps, side) }
        }
        RankedItem(MapRank.Download) { VoiceDownload(state, side) }
        RankedItem(if (driving) MapRank.Download else MapRank.Asked) { MapDownload(state, side) }
        RankedItem(MapRank.Nearby, Alignment.End) {
            AskingToEndTrip(driving, panel.trip.stop) {
                NearbyOnMap(
                    state = state,
                    drive = drive,
                    actions = panel.nearby,
                    open = panel.places,
                    closeRoute = panel.library.close,
                    offerAlong = !showJunction || junction.view == null,
                )
            }
        }
        // Apart from the chips: it was asked for, so it takes what room is left and scrolls in it.
        RankedItem(MapRank.Picked, Alignment.End, scrolls = true) {
            AskingToEndTrip(driving, panel.trip.stop) {
                NearbyPicked(state, drive, panel.nearby, panel.places, panel.library.close)
            }
        }
    }
}

/** Whether a hard junction is drawn. On a low map the picture would be a strip that shows nothing. */
internal fun UiState.showsJunction(
    mapHeight: Dp,
    beside: Boolean,
    fontScale: Float = 1f,
): Boolean {
    if (phase != Phase.Driving || paused || !preferences.junctionView) return false
    return roomOverMap(mapHeight, beside, buttons = false) >= junctionRoom(beside, fontScale)
}

/** The words over and under the picture grow with the letters, past those the room was measured with. */
internal fun junctionRoom(
    beside: Boolean,
    fontScale: Float,
): Dp {
    val grown = (fontScale - JUNCTION_FONT_SCALE).coerceAtLeast(0f)
    return if (beside) SIDE_JUNCTION_ROOM + SIDE_JUNCTION_WORDS * grown else JUNCTION_ROOM + JUNCTION_WORDS * grown
}

/** The least height for the turn, the picture of a junction under it and one notice. */
private val JUNCTION_ROOM = 390.dp

/** The same beside the vehicle, where the picture is lower and the notices wait. */
private val SIDE_JUNCTION_ROOM = 240.dp

/** What of those is words, and the letter size up to which they fit as they are. */
private val JUNCTION_WORDS = 240.dp
private val SIDE_JUNCTION_WORDS = 130.dp
private const val JUNCTION_FONT_SCALE = 1.3f

/** What the menu button takes in the low corner of the map during a trip, under a banner at the side. */
private val LOW_MENU_ROOM = MAP_CREDIT_ROOM + 12.dp + 56.dp

/** The height over a map of [mapHeight] that ends before the vehicle, or before the buttons on the first screen. */
internal fun UiState.roomOverMap(
    mapHeight: Dp,
    /** The banner is beside the vehicle and not above it. */
    beside: Boolean,
    buttons: Boolean,
): Dp =
    when {
        phase == Phase.Driving && !beside -> mapHeight * VEHICLE_HEIGHT_FRACTION - VEHICLE_SIZE / 2
        phase == Phase.Driving -> mapHeight - LOW_MENU_ROOM
        atHome() && buttons -> mapHeight - HOME_BUTTONS_ROOM
        else -> mapHeight - MAP_CREDIT_ROOM
    }.coerceAtLeast(0.dp)

/** The buttons over the map. While driving the banner owns the top edge, so the menu is in the low corner, within reach of the thumb. */
@Composable
internal fun MapControls(
    state: UiState,
    panel: PanelActions,
    picking: Boolean,
    onOpenMenu: () -> Unit,
    onLocate: () -> Unit,
    /** Whether the buttons of the first screen have their room. */
    buttons: Boolean,
) {
    if (picking && state.phase != Phase.Driving) {
        // In the middle of the whole map, the part under the panel included: that is the point taken.
        Box(Modifier.fillMaxSize()) { PickPin() }
        return
    }
    val insets = WindowInsets.safeDrawing.only(mapInsets(LocalPanelBeside.current))
    val edge = Modifier.windowInsetsPadding(insets).padding(12.dp)
    BoxWithConstraints(Modifier.fillMaxSize().padding(bottom = mapUnderPanel())) {
        if (state.atHome()) {
            HomeBar(onOpenMenu, panel.search, edge.align(Alignment.TopCenter)) { CommandMic(state, panel, onOpenMenu) }
            if (buttons) LocateButton(askingLocationFirst(onLocate))
        } else if (state.phase == Phase.Driving) {
            val low = WindowInsets.safeDrawing.only(lowInsets(LocalPanelBeside.current))
            val corner = Modifier.align(Alignment.BottomStart).windowInsetsPadding(low).padding(12.dp)
            // The kinds of a mark take the whole width while they are asked.
            val place = lowButtonsPlace(maxWidth.value, maxHeight.value, LocalPanelBeside.current)
            if (place == LowButtonsPlace.None) {
                // Never out of reach, even where it covers a part of the turn.
                if (!menuInTripPanel()) MenuButton(onOpenMenu, corner)
                return@BoxWithConstraints
            }
            if (!state.markingAlert) {
                LowButtons(
                    corner.padding(bottom = MAP_CREDIT_ROOM),
                    aside = place == LowButtonsPlace.Aside,
                    menu = { if (!menuInTripPanel()) MenuButton(onOpenMenu) },
                    mic = { FloatingCommandMic(state, panel, onOpenMenu) },
                )
            }
            val end = Modifier.align(Alignment.BottomEnd).windowInsetsPadding(low).padding(12.dp)
            MarkAlertButton(end.padding(bottom = MAP_CREDIT_ROOM))
        } else {
            MenuButton(onOpenMenu, edge.align(Alignment.TopStart))
        }
    }
}

/** The two buttons in the low corner of a trip. Under a banner one is over the other: the middle is for the name of the road. */
@Composable
private fun LowButtons(
    modifier: Modifier,
    /** One beside the other: under a banner at the side, or on a map too low for both. */
    aside: Boolean,
    menu: @Composable () -> Unit,
    mic: @Composable () -> Unit,
) {
    val gap = Arrangement.spacedBy(12.dp)
    if (aside) {
        Row(modifier, horizontalArrangement = gap) {
            menu()
            mic()
        }
    } else {
        Column(modifier, verticalArrangement = gap) {
            mic()
            menu()
        }
    }
}

/** The edges the buttons low on the map keep clear of. Beside the panel the map reaches the bottom of the window. */
internal fun lowInsets(beside: Boolean): WindowInsetsSides =
    if (beside) WindowInsetsSides.Bottom + WindowInsetsSides.Start else WindowInsetsSides.Horizontal

/** Where the banner and its cards go in the map, no lower than [height]. */
internal fun BoxScope.bannerRoom(
    place: BannerPlace,
    insets: WindowInsets,
    state: UiState,
    height: Dp,
): Modifier =
    Modifier
        .align(if (place.atStart) Alignment.TopStart else Alignment.TopCenter)
        .heightIn(max = height)
        .overMap(insets, state.atHome(), place)

/** Clear of the edges of the window, of the search on the first screen, and no wider than a banner is read. */
internal fun Modifier.overMap(
    insets: WindowInsets,
    atHome: Boolean,
    place: BannerPlace,
) = windowInsetsPadding(insets)
    .padding(MAP_MARGIN)
    .padding(top = if (atHome) HOME_BAR_ROOM else 0.dp)
    .widthIn(max = place.maxWidthDp?.dp ?: Dp.Unspecified)

/** The least of the map, below its upper edge, that has room for the search, a word on the GPS and the button over the first screen. */
@Composable
internal fun homeRoom(
    insets: WindowInsets,
    gps: GpsSight,
): Dp {
    val density = LocalDensity.current
    val top = with(density) { insets.getTop(this).toDp() } + MAP_MARGIN + HOME_BAR_ROOM
    // On a map too low for both, a GPS that sees nothing is told instead of offering what needs it.
    val told = if (gpsWords(gps) == null) 0.dp else HOME_BAR_ROOM * density.fontScale.coerceAtLeast(1f)
    return top + told + HOME_BUTTONS_ROOM
}
