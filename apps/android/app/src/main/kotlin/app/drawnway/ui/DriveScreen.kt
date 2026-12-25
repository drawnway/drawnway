package app.drawnway.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.BuildConfig
import app.drawnway.ElectricActions
import app.drawnway.FolderActions
import app.drawnway.LineActions
import app.drawnway.Phase
import app.drawnway.R
import app.drawnway.RouteToolActions
import app.drawnway.UiState
import app.drawnway.WayBackActions
import app.drawnway.arrivalSide
import app.drawnway.askingLocationFirst
import app.drawnway.avoidedOnMap
import app.drawnway.core.DriveNotice
import app.drawnway.core.DriveState
import app.drawnway.core.MapArea
import app.drawnway.core.Point
import app.drawnway.forSearch
import app.drawnway.hint
import app.drawnway.hoursOf
import app.drawnway.middle
import app.drawnway.nextStage
import app.drawnway.placeText
import app.drawnway.pointsBack
import app.drawnway.pointsOnMap
import app.drawnway.rehearsing
import app.drawnway.resumableRoute
import app.drawnway.shownLine
import app.drawnway.stopsOnMap
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The whole screen: the map with the turn banner over it, and the panel under it.
 *
 * [state] changes when the trip, the route or a setting does. The position that changes every
 * second is [drive], read only by the few small composables that show it, so the screen
 * itself is not redrawn once per fix.
 */
@Composable
fun DriveScreen(
    state: UiState,
    drive: StateFlow<DriveState?>,
    onOpenRoute: () -> Unit,
    library: LibraryActions,
    menu: MenuActions,
    places: PlaceActions,
    onStart: () -> Unit,
    onDemo: () -> Unit,
    onFreeDrive: () -> Unit,
    onRecord: () -> Unit,
    trip: TripActions,
    nearby: NearbyActions,
    onGoNow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val units = state.preferences.unitsInUse
    // The map of a route is cut along its line. A place to head for has none.
    val hasRoute = state.route?.line?.isNotEmpty() == true
    val hasMissed = state.missedTurns.isNotEmpty()
    val hasLearned = state.tripStarts.isNotEmpty()
    val part = state.partNews()
    val lists =
        remember(state.trips, state.maps, hasRoute, state.tracker, hasMissed, hasLearned, part) {
            MenuLists(state.trips, state.maps, hasRoute, state.tracker, hasMissed, hasLearned, part)
        }
    // From a route opened or driven to its end back is the list, as its button says, and not the way out of the app.
    BackHandler(enabled = state.phase == Phase.Ready || state.phase == Phase.Arrived, onBack = library.close)
    BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }
    ClosedByWhatOpens(state.route?.id to state.place, drawer)
    DarkTopUnder(drawer)
    val signs = providedSignStyle(state)
    val shown =
        arrayOf(LocalUnits provides units, LocalNearbyPlaces provides state.nearby.of(state.route).places, signs, state.providedPlates())
    val own = LocalOwnAlerts provides state.ownAlertsUi(menu.ownAlerts)
    val always = LocalAlwaysAvoided provides rememberAlwaysAvoided(state.keptAvoided, state.keptStreets, places.roads)
    val back = LocalWayBack provides trip.wayBack.shown
    val closing = LocalCloseNotice provides trip.closeNotice
    CompositionLocalProvider(
        *shown,
        own,
        always,
        back,
        closing,
        LocalStops provides state.stopsOnMap(),
        LocalAvoided provides state.avoidedOnMap(),
    ) {
        ModalNavigationDrawer(
            drawerState = drawer,
            // A swipe on the map moves the map. The menu opens from its button and closes by a swipe.
            gesturesEnabled = drawer.isOpen,
            drawerContent = {
                AskingToEndTrip(state.phase == Phase.Driving, trip.stop) {
                    MenuOverMap(state.preferences, menu, lists, library, places, drawer.isOpen) { scope.launch { drawer.close() } }
                }
            },
            modifier = modifier,
        ) {
            var searching by rememberSaveable { mutableStateOf(false) }
            // A route or a place opened from another app takes the screen, and the search does not come back after it.
            LaunchedEffect(state.phase, state.place?.point) {
                if (state.phase != Phase.Idle || state.place != null) searching = false
            }
            Content(
                state = state,
                drive = drive,
                onOpenMenu = { scope.launch { drawer.open() } },
                panel =
                    PanelActions(onOpenRoute, library, menu, places, onStart, onDemo, onFreeDrive, onRecord, trip, nearby, onGoNow) {
                        searching = true
                    },
                searching = searching,
                onSearched = { searching = false },
            )
        }
    }
}

/** What the panel under the map can ask for. One value, so it is passed down whole. */
internal class PanelActions(
    val openRoute: () -> Unit,
    val library: LibraryActions,
    val menu: MenuActions,
    val places: PlaceActions,
    val start: () -> Unit,
    /** Starts with the route driving itself. */
    val demo: () -> Unit,
    /** Drives with no route. */
    val freeDrive: () -> Unit,
    /** Drives with no route and makes one of the way driven. */
    val record: () -> Unit,
    val trip: TripActions,
    val nearby: NearbyActions,
    /** Opens the calculated route selected and starts the trip. */
    val goNow: () -> Unit,
    /** Opens the search for a place. */
    val search: () -> Unit,
)

@Composable
private fun Content(
    state: UiState,
    drive: StateFlow<DriveState?>,
    onOpenMenu: () -> Unit,
    panel: PanelActions,
    searching: Boolean,
    onSearched: () -> Unit,
) {
    val picking = remember { PickOnMap() }
    var located by remember { mutableIntStateOf(0) }
    // A place or a route opened from another app takes the place of the one being picked.
    LaunchedEffect(state.phase, state.place?.point) {
        if (state.phase != Phase.Idle || state.place != null) picking.on = false
    }
    // Only where it can lead somewhere: a trip or a route that opens takes the search away.
    val searchShown = searching && state.phase == Phase.Idle
    val locate = askingLocationFirst { located++ }
    Box(if (searchShown) Modifier.clearAndSetSemantics { } else Modifier) {
        MapWithPanel(state, drive, onOpenMenu, panel, picking, located, locate)
    }
    if (state.phase != Phase.Driving) EndsDialog(state.endsOn, panel.places.roads)
    state.tracks?.let { TrackDialog(it, panel.library.line) }
    state.brought?.let { BroughtDialog(it, panel.library.line.broughtSeen) }
    if (state.phase != Phase.Driving) RouteToolsHost(state, panel.library)
    OverScreen(searchShown) {
        SearchScreen(state.forSearch(), panel.places, panel.library.open, onPickOnMap = { picking.on = true }, onDone = onSearched)
    }
}

/** A place being picked by moving the map under a mark. */
@Stable
internal class PickOnMap {
    var on by mutableStateOf(false)

    /** The part of the map on screen when it last came to rest. */
    var area: MapArea? = null
}

@Composable
private fun MapWithPanel(
    state: UiState,
    drive: StateFlow<DriveState?>,
    onOpenMenu: () -> Unit,
    panel: PanelActions,
    picking: PickOnMap,
    located: Int,
    onLocate: () -> Unit,
) {
    val styleUrl = if (LocalDarkTheme.current) BuildConfig.MAP_STYLE_NIGHT else BuildConfig.MAP_STYLE_DAY
    val saving = state.preferences.saveBattery || rememberPowerSaving()
    MapAndPanel(
        map = { room ->
            // Beside the map, the far edge of the window is the panel's to keep clear of.
            val topInsets = WindowInsets.safeDrawing.only(mapInsets(LocalPanelBeside.current))
            BoxWithConstraints(room) {
                val banner = bannerFrame(maxWidth, shown = state.phase == Phase.Driving && !state.paused)
                val junction = remember { JunctionState() }
                val showJunction = state.showsJunction(maxHeight, banner.place.atStart)
                MapPane(
                    styleUrl = styleUrl,
                    line = state.shownLine(),
                    along = state.route?.along.orEmpty(),
                    places = state.pointsOnMap(),
                    place = rememberAvoidingTarget(state, panel.places, panel.library.line).copy(locate = located),
                    marks = state.roadMarks,
                    junction = junction.takeIf { showJunction },
                    drive = drive,
                    blind = state.signalLost,
                    onArea = {
                        picking.area = it
                        panel.menu.mapMoved(it)
                    },
                    look = state.preferences.look,
                    modifier = Modifier.fillMaxSize(),
                    saving = saving,
                    follow = with(state.preferences) { FollowChoice(northUp, zoom.levels, buildings, flatMap) },
                    coveredStart = banner.covered,
                    roadName = state.preferences.roadName,
                    onDevice = panel.menu.offline.drawsMap(),
                )
                val gps = rememberGpsSight(driving = state.phase == Phase.Driving)
                val top = with(LocalDensity.current) { topInsets.getTop(this).toDp() } + MAP_MARGIN + HOME_BAR_ROOM
                // On a map too low for both, a GPS that sees nothing is told instead of offering what needs it.
                val told = if (gpsWords(gps) == null) 0.dp else HOME_BAR_ROOM * LocalDensity.current.fontScale.coerceAtLeast(1f)
                val buttons = maxHeight >= top + told + HOME_BUTTONS_ROOM
                OverMap(
                    state = state,
                    drive = drive,
                    panel = panel,
                    junction = junction,
                    showJunction = showJunction,
                    gps = gps,
                    modifier =
                        Modifier
                            .align(if (banner.place.atStart) Alignment.TopStart else Alignment.TopCenter)
                            .heightIn(max = state.roomOverMap(maxHeight, banner.place.atStart, buttons))
                            .windowInsetsPadding(topInsets)
                            .padding(MAP_MARGIN)
                            .padding(top = if (state.atHome()) HOME_BAR_ROOM else 0.dp)
                            .widthIn(max = banner.place.maxWidthDp?.dp ?: Dp.Unspecified),
                )
                MapControls(state, panel, picking.on, onOpenMenu, onLocate, buttons)
            }
        },
        panel = { room -> Panel(state, drive, panel, picking, room) },
        keepMap = state.phase == Phase.Ready,
        leastMap = if (state.atHome()) HOME_MAP_ROOM else 0.dp,
    )
}

/**
 * Reads the position and hands the banner its values, formatting the distance only when what
 * it shows changes. This is the one place the banner is exposed to every fix.
 */
@Composable
internal fun DriveBanner(
    drive: StateFlow<DriveState?>,
    onSay: (following: Boolean) -> Unit,
    toPlace: Boolean,
    /** The hard junction ahead, when there is one and the driver wants to see it. */
    junction: JunctionState? = null,
    clearColors: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val current = drive.collectAsStateWithLifecycle().value ?: return
    // The same value until the arrow moves a step or the side changes, so that the banners
    // are not redrawn on every fix.
    val turn = current.turnTowardDeg?.toFloat()?.let(::toward)
    if (toPlace) {
        PlaceBanner(turn, rememberDistanceText(current.remainingM), modifier)
        return
    }
    val next = current.next ?: return
    val distanceText = rememberDistanceText(next.distanceM)
    val away = current.offRouteByM?.let { rememberDistanceText(it) }
    TurnBanner(
        sign = next.sign,
        distanceText = distanceText,
        // A turn of the way back is told from one of the route.
        street = next.street ?: stringResource(R.string.back_to_route).takeIf { current.wayBack },
        offRoute = current.pointsBack,
        onSay = onSay,
        modifier = modifier,
        offRouteBy = away,
        backToRoute = turn,
        then = next.after.ifEmpty { listOfNotNull(next.then) },
        signpost = next.signpost(),
        lanes = laneRowOf(next.lanes.takeUnless { current.pointsBack }.orEmpty()),
        junction = junction?.view,
        clearColors = clearColors,
    )
}

/** What the driver can ask of a trip under way. */
class TripActions(
    val stop: () -> Unit,
    val pause: () -> Unit,
    val resume: () -> Unit,
    /** Says the next maneuver again. */
    val repeat: (following: Boolean) -> Unit,
    /** Hands a line of text to the app the driver picks: the arrival time, or how the trip went. */
    val share: (String) -> Unit,
    /** Leaves out the next stop, given how many are ahead. */
    val skipStop: (Int) -> Unit = {},
    /** The path back to the route, asked for by hand while off it. */
    val wayBack: WayBackActions = WayBackActions(),
    /** The road ahead is closed. */
    val closed: () -> Unit = {},
    /** A notice over the map was closed. */
    val closeNotice: (DriveNotice) -> Unit = {},
    /** The battery of an electric car on the way. */
    val electric: ElectricActions = ElectricActions(),
)

/** What the list of saved routes can ask for. One value, so the screen passes it down whole. */
class LibraryActions(
    val open: (String) -> Unit,
    /** Opens a route to be driven from its end to its start. */
    val openReversed: (String) -> Unit,
    /** Hands the route's file to another app. */
    val share: (String) -> Unit,
    /** Hands the route to another app as a GPX file, whatever format it was imported in. */
    val shareGpx: (String) -> Unit,
    val shareLink: (String) -> Unit,
    /** Shows the route as a code for a phone beside this one. */
    val shareCode: (String) -> Unit,
    /** Opens the route on the drawing screen, to be changed. */
    val change: (String) -> Unit,
    /** Opens the route on the drawing screen, to put the way there before it. */
    val wayTo: (id: String, reversed: Boolean) -> Unit,
    /** Takes up the trip the app was closed under. */
    val resume: () -> Unit,
    /** Not now: the offer is made again the next time the app opens. */
    val putOffTrip: () -> Unit,
    /** Opens a saved route and starts on it, unless it asks something first. */
    val startNow: (String) -> Unit = {},
    val rename: (String, String) -> Unit,
    val delete: (String) -> Unit,
    /** Puts the route on the home screen of the phone. Null where that takes none. */
    val pin: ((String) -> Unit)? = null,
    val folders: FolderActions = FolderActions(),
    /** Keeps the map along a route on the device. */
    val keepOffline: (String) -> Unit,
    val dropOffline: (String) -> Unit,
    val close: () -> Unit,
    /** Keeps the way just driven to a place as a route. */
    val keepDriven: () -> Unit,
    /** Holds an imported or drawn route against the map. */
    val check: CheckActions,
    /** Opens the screen where a route is drawn on the map. */
    val draw: () -> Unit = {},
    /** The other lines of a file, the notes on a route and the look at its junctions. */
    val line: LineActions = LineActions(),
    /** Cuts, joins and compares saved routes, and brings in a folder of them. */
    val tools: RouteToolActions = RouteToolActions(),
)

/** The text of [meters], written again only when the rounded distance changes. */
@Composable
internal fun rememberDistanceText(meters: Double): String {
    val shown = shownDistance(meters, LocalUnits.current)
    val locale = LocalResources.current.configuration.locales[0]
    return remember(shown, locale) { formatShown(shown, locale) }
}

@Composable
private fun Panel(
    state: UiState,
    drive: StateFlow<DriveState?>,
    actions: PanelActions,
    picking: PickOnMap,
    modifier: Modifier = Modifier,
) {
    Surface(shadowElevation = 8.dp, modifier = modifier) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier =
                Modifier
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(panelInsets(LocalPanelBeside.current)))
                    .panelScroll(state.phase, state.atHome())
                    .padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
            state.hint()?.let { HintNote(it) { seen -> actions.menu.change { kept -> kept.copy(hintsSeen = kept.hintsSeen + seen) } } }
            when (state.phase) {
                Phase.Idle -> {
                    if (picking.on) Picking(picking, actions.places.pin) else IdlePanel(state, actions)
                }

                Phase.Loading -> {
                    Text(stringResource(R.string.loading_route), style = MaterialTheme.typography.titleMedium)
                }

                Phase.Ready -> {
                    val rehearsal = state.rehearsing()
                    if (rehearsal == null) ReadyPanel(state.route, state, actions) else RehearsalPanel(rehearsal, actions.library.line)
                }

                Phase.Driving -> {
                    DrivingPanel(
                        drive = drive,
                        preferences = state.preferences,
                        trip = state.tripView(),
                        onMute = { actions.menu.change { it.copy(muted = !it.muted) } },
                        actions = actions.trip,
                    )
                }

                Phase.Arrived -> {
                    ArrivedSummary(state.totals, actions.trip.share, remember(state.route, state.plan) { state.arrivalSide() })
                    remember(state.route, state.plan, state.totals) { state.lastWalk() }?.let { LastWalkText(it) }
                    if (state.route?.line?.isNotEmpty() == true) {
                        Text(stringResource(R.string.never_again_hint), style = MaterialTheme.typography.bodyLarge)
                    }
                    ChargeArrived(actions.trip.electric)
                    KeepDriven(state.driven, actions.library.keepDriven)
                    remember(state.route, state.saved) { state.nextStage() }?.let { next ->
                        val name = next.name ?: stringResource(R.string.unnamed_route)
                        PrimaryButton(stringResource(R.string.stage_next, name), { actions.library.open(next.id) })
                    }
                    PrimaryButton(stringResource(R.string.choose_another), actions.library.close)
                }
            }
            PanelNews(state, actions.menu.installVoice, actions.places.parkHere)
        }
    }
}

/** The list of routes in a screen that scrolls scrolls too, and is no taller than this. */
private val LIST_IN_SCROLL = 360.dp

/** Before a route is chosen: a trip to take up again, the saved routes and the way to open a file. */
@Composable
private fun ColumnScope.IdlePanel(
    state: UiState,
    actions: PanelActions,
) {
    state.place?.let { place ->
        PlacePanel(place, state.marks, actions.places, state.plan.takesStops, state.findingRoad, state.hoursOf(place))
        return
    }
    if (state.plan.choosing || state.plan.adding) {
        RoadPlanning(state, actions.places, actions.goNow, actions.search)
        return
    }
    val regions by actions.menu.offline.regions.state
        .collectAsStateWithLifecycle()
    OfflineNotice(regions.rows.any { it.keptBytes > 0 })
    TripToResume(state, actions.library)
    UsualTrip(state, actions)
    state.parked?.let {
        ParkedCarRow(it, actions.places.headFor, actions.places.forgetParked)
        WalkFromHere(it)
    }
    TrackedCarRow(state.tracker, actions.menu.tracker, actions.places.showFound)
    val scrolls = homeScrolls()
    // Where the screen scrolls, bringing a route comes before the list, which may be long.
    if (scrolls) OwnLine(state, actions)
    VehicleSwitch(state.preferences, actions.menu.change)
    if (state.saved.isNotEmpty()) {
        // The buttons below are measured first: on a short window the list
        // gets what is left, never the room of the buttons.
        SavedRoutes(
            routes = state.saved,
            actions = actions.library,
            offline = rememberRouteMaps(state),
            order = state.preferences.order,
            onOrder = { order -> actions.menu.change { it.copy(order = order) } },
            modifier = if (scrolls) Modifier.heightIn(max = LIST_IN_SCROLL) else Modifier.weight(1f, fill = false),
        )
    }
    if (!scrolls) OwnLine(state, actions)
    // Seldom used, so it never takes the room of a route.
    BringFolderButton(actions.library.tools)
}

/** The trip that was cut short, to take up again. */
@Composable
private fun TripToResume(
    state: UiState,
    library: LibraryActions,
) {
    val toPlace = state.resumable?.place
    val trip =
        toPlace?.let { it.name ?: placeText(it.point) } ?: state.resumableRoute()?.let { it.name ?: stringResource(R.string.unnamed_route) }
    if (trip != null) ResumeOffer(trip, library.resume, library.putOffTrip)
}

/** The ways to a route of one's own: the drive just made, a file, a drawing. */
@Composable
private fun OwnLine(
    state: UiState,
    actions: PanelActions,
) {
    KeepDriven(state.driven, actions.library.keepDriven)
    OwnLineButtons(actions.openRoute, actions.library.draw, askingLocationFirst(actions.record))
    // Who has routes knows where they come from. The menu keeps the way there.
    if (state.saved.isEmpty()) WhereToDrawButton()
}

@Composable
private fun Picking(
    picking: PickOnMap,
    onPick: (Point) -> Unit,
) {
    BackHandler { picking.on = false }
    PickPanel(
        onUse = {
            picking.area?.let { onPick(it.middle) }
            picking.on = false
        },
        onCancel = { picking.on = false },
    )
}

@Composable
internal fun PrimaryButton(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    Button(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
        Text(label, fontSize = 20.sp)
    }
}
