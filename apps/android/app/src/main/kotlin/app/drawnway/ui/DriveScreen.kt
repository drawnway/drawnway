package app.drawnway.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.BuildConfig
import app.drawnway.LoadedRoute
import app.drawnway.Note
import app.drawnway.Phase
import app.drawnway.Problem
import app.drawnway.R
import app.drawnway.UiState
import app.drawnway.WayBackActions
import app.drawnway.avoidedOnMap
import app.drawnway.core.DriveState
import app.drawnway.deviceCountry
import app.drawnway.hint
import app.drawnway.markedPlaces
import app.drawnway.placeText
import app.drawnway.pointsBack
import app.drawnway.pointsOnMap
import app.drawnway.recentToOffer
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
    trip: TripActions,
    nearby: NearbyActions,
    modifier: Modifier = Modifier,
) {
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val units = state.preferences.unitsIn(deviceCountry())
    // The map of a route is cut along its line. A place to head for has none.
    val hasRoute = state.route?.line?.isNotEmpty() == true
    val lists = remember(state.trips, state.maps, hasRoute, state.tracker) { MenuLists(state.trips, state.maps, hasRoute, state.tracker) }
    BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }
    val shown = arrayOf(LocalUnits provides units, LocalNearbyPlaces provides state.nearby.of(state.route).places)
    val always = LocalAlwaysAvoided provides rememberAlwaysAvoided(state.keptAvoided, state.keptStreets, places.roads)
    val back = LocalWayBack provides trip.wayBack.shown
    CompositionLocalProvider(*shown, always, back, LocalStops provides state.stopsOnMap(), LocalAvoided provides state.avoidedOnMap()) {
        ModalNavigationDrawer(
            drawerState = drawer,
            // A swipe on the map moves the map. The menu opens from its button and closes by a swipe.
            gesturesEnabled = drawer.isOpen,
            drawerContent = {
                // A download shows its progress and its end on the map screen, behind the menu.
                Menu(state.preferences, units, menu, lists, onDownload = { scope.launch { drawer.close() } })
            },
            modifier = modifier,
        ) {
            Content(
                state = state,
                drive = drive,
                onOpenMenu = { scope.launch { drawer.open() } },
                panel = PanelActions(onOpenRoute, library, menu, places, onStart, onDemo, onFreeDrive, trip, nearby),
            )
        }
    }
}

/** What the panel under the map can ask for. One value, so it is passed down whole. */
private class PanelActions(
    val openRoute: () -> Unit,
    val library: LibraryActions,
    val menu: MenuActions,
    val places: PlaceActions,
    val start: () -> Unit,
    /** Starts with the route driving itself. */
    val demo: () -> Unit,
    /** Drives with no route. */
    val freeDrive: () -> Unit,
    val trip: TripActions,
    val nearby: NearbyActions,
)

@Composable
private fun Content(
    state: UiState,
    drive: StateFlow<DriveState?>,
    onOpenMenu: () -> Unit,
    panel: PanelActions,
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
                val showJunction = state.phase == Phase.Driving && !state.paused && state.preferences.junctionView
                MapPane(
                    styleUrl = styleUrl,
                    line = state.shownLine(),
                    along = state.route?.along.orEmpty(),
                    places = state.pointsOnMap(),
                    place = rememberAvoidingTarget(state, panel.places),
                    marks = state.roadMarks,
                    junction = junction.takeIf { showJunction },
                    drive = drive,
                    onArea = panel.menu.mapMoved,
                    look = state.preferences.look,
                    modifier = Modifier.fillMaxSize(),
                    saving = saving,
                    follow = with(state.preferences) { FollowChoice(northUp, zoom.levels, buildings, flatMap) },
                    coveredStart = banner.covered,
                    roadName = state.preferences.roadName,
                )
                val driving = state.phase == Phase.Driving
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier =
                        Modifier
                            .align(if (banner.place.atStart) Alignment.TopStart else Alignment.TopCenter)
                            .windowInsetsPadding(topInsets)
                            .padding(MAP_MARGIN)
                            .widthIn(max = banner.place.maxWidthDp?.dp ?: Dp.Unspecified),
                ) {
                    if (driving && !state.paused) DrivingCards(state, drive, panel.trip, junction.takeIf { showJunction })
                    // Beside the menu button outside a trip, under the banner during one.
                    val beside = Modifier.padding(horizontal = if (driving) 0.dp else 60.dp)
                    Downloads(state, beside)
                    NearbyOnMap(
                        state = state,
                        drive = drive,
                        actions = panel.nearby,
                        open = panel.places,
                        closeRoute = panel.library.close,
                        modifier = Modifier.align(Alignment.End),
                        offerAlong = !showJunction || junction.view == null,
                    )
                }
                if (!driving) {
                    // While driving the banner owns the top edge, and the menu is not for a moving car.
                    MenuButton(onOpenMenu, Modifier.align(Alignment.TopStart).windowInsetsPadding(topInsets).padding(12.dp))
                }
            }
        },
        panel = { room -> Panel(state, drive, panel, room) },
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
        street = next.street,
        offRoute = current.pointsBack,
        onSay = onSay,
        modifier = modifier,
        offRouteBy = away,
        backToRoute = turn,
        then = next.then,
        signpost = next.signpost(),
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
    /** Takes up the trip the app was closed under. */
    val resume: () -> Unit,
    val forgetTrip: () -> Unit,
    val rename: (String, String) -> Unit,
    val delete: (String) -> Unit,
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
    modifier: Modifier = Modifier,
) {
    Surface(shadowElevation = 8.dp, modifier = modifier) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier =
                Modifier
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(panelInsets(LocalPanelBeside.current)))
                    .panelScroll(state.phase)
                    .padding(horizontal = 20.dp, vertical = 16.dp),
        ) {
            val route = state.route
            state.hint()?.let { HintNote(it) { seen -> actions.menu.change { kept -> kept.copy(hintsSeen = kept.hintsSeen + seen) } } }
            when (state.phase) {
                Phase.Idle -> {
                    IdlePanel(state, actions)
                }

                Phase.Loading -> {
                    Text(stringResource(R.string.loading_route), style = MaterialTheme.typography.titleMedium)
                }

                Phase.Ready -> {
                    if (route != null) {
                        RouteSummary(route, rememberDistanceText(route.lengthMeters))
                        RouteMapRow(route, state, actions.library.keepOffline, actions.library.dropOffline)
                        CheckedRouteRows(route, state, actions.places.roads, actions.library.check)
                    }
                    PrimaryButton(stringResource(R.string.start), actions.start)
                    OtherStarts(onChooseAnother = actions.library.close, onDemo = actions.demo.takeIf { route?.toPlace == null })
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
                    ArrivedSummary(state.totals, actions.trip.share)
                    KeepDriven(state.driven, actions.library.keepDriven)
                    PrimaryButton(stringResource(R.string.choose_another), actions.library.close)
                }
            }
            val message = statusText(state)
            if (message != null) {
                Text(
                    text = message,
                    color = if (state.problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            if (state.problem == null && state.voiceMissing) {
                TextButton(onClick = actions.menu.installVoice, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.install_voice))
                }
            }
        }
    }
}

/** Before a route is chosen: a trip to take up again, the saved routes and the way to open a file. */
@Composable
private fun ColumnScope.IdlePanel(
    state: UiState,
    actions: PanelActions,
) {
    state.place?.let { place ->
        PlacePanel(place, state.marks, actions.places, state.plan.takesStops)
        return
    }
    if (state.plan.choosing || state.plan.adding) {
        RoadPlanning(state, actions.places)
        return
    }
    val toPlace = state.resumable?.place
    val trip =
        toPlace?.let { it.name ?: placeText(it.point) } ?: state.resumableRoute()?.let { it.name ?: stringResource(R.string.unnamed_route) }
    if (trip != null) ResumeOffer(trip, actions.library.resume, actions.library.forgetTrip)
    MarkedPlaces(markedPlaces(state.places, state.marks), actions.places.headFor)
    state.parked?.let { ParkedCarRow(it, actions.places.headFor, actions.places.forgetParked) }
    TrackedCarRow(state.tracker, actions.menu.tracker, actions.places.showFound)
    if (state.saved.isNotEmpty()) {
        // The buttons below are measured first: on a short window the list
        // gets what is left, never the room of the buttons.
        SavedRoutes(
            routes = state.saved,
            actions = actions.library,
            offline = rememberRouteMaps(state),
            order = state.preferences.order,
            onOrder = { order -> actions.menu.change { it.copy(order = order) } },
            modifier = Modifier.weight(1f, fill = false),
        )
    }
    KeepDriven(state.driven, actions.library.keepDriven)
    PrimaryButton(stringResource(R.string.open_route), actions.openRoute)
    OutlinedButton(onClick = actions.freeDrive, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(R.string.just_drive))
    }
    OutlinedButton(onClick = actions.library.draw, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(stringResource(R.string.draw_route))
    }
    PlaceEntry(state.places, recentToOffer(state.recent, state.places), actions.places)
}

/** The one line under the buttons: what went wrong, or that the voice is missing. */
@Composable
private fun statusText(state: UiState): String? {
    val blocked = state.blocked
    if (state.problem == Problem.NoRoadAround && blocked != null) {
        return stringResource(R.string.error_no_road_around_named, enteredName(blocked))
    }
    val text =
        when (state.problem) {
            Problem.BadFile -> R.string.error_bad_file
            Problem.FileTooLarge -> R.string.error_file_too_large
            Problem.FileCompressed -> R.string.error_file_compressed
            Problem.FileWithoutLine -> R.string.error_file_no_line
            Problem.FileBadPoint -> R.string.error_file_bad_point
            Problem.FileTooLong -> R.string.error_file_too_long
            Problem.NoLocation -> R.string.error_no_gps_permission
            Problem.NoGps -> R.string.error_no_gps
            Problem.LocationOff -> R.string.location_disabled
            Problem.NavigationStart -> R.string.error_navigation_start
            Problem.NameTaken -> R.string.error_name_taken
            Problem.Library -> R.string.error_library
            Problem.RouteNotKept -> R.string.error_route_not_kept
            Problem.Backup -> R.string.error_backup
            Problem.MapTooLarge -> R.string.error_map_too_large
            Problem.MapDownload -> R.string.error_map_download
            Problem.MapWait -> R.string.error_map_wait
            Problem.PlaceUnread -> R.string.error_place_unread
            Problem.LinkUnreadable -> R.string.error_link_unreadable
            Problem.LinkNewer -> R.string.error_link_newer
            Problem.PlacesFull -> R.string.error_places_full
            Problem.NoRoad -> R.string.error_no_road
            Problem.NoRoadAround -> R.string.error_no_road_around
            Problem.RoadService -> R.string.error_road_service
            Problem.Other -> R.string.error_generic
            null -> quietText(state)
        }
    return text?.let { stringResource(it) }
}

/** With nothing wrong: what the trip lacks, or what just went well. */
private fun quietText(state: UiState): Int? =
    when {
        state.phase == Phase.Driving && state.signalLost -> R.string.signal_lost
        state.phase == Phase.Driving && state.breakDue -> R.string.break_due
        state.voiceMissing -> R.string.speech_unavailable
        else -> state.note?.let(::noteText)
    }

@Composable
private fun RouteSummary(
    route: LoadedRoute,
    length: String,
) {
    val turns = pluralStringResource(R.plurals.turns, route.turns, route.turns)
    val reversed = if (route.reversed) " · ${stringResource(R.string.reversed)}" else ""
    // A place has no length and no turns to count: what is known of the way is that no road is.
    val about = if (route.toPlace != null) stringResource(R.string.no_road_known) else "$length · $turns$reversed"
    Column {
        if (route.name != null) {
            Text(route.name, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Text(
            about,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PrimaryButton(
    label: String,
    onClick: () -> Unit,
) {
    Button(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)) {
        Text(label, fontSize = 20.sp)
    }
}

/** Under Start: back to the list, or let the route drive itself. */
@Composable
private fun OtherStarts(
    onChooseAnother: () -> Unit,
    onDemo: (() -> Unit)?,
) {
    // Side by side while both fit: with a large font each takes its own line, and no word is cut.
    FlowRow(horizontalArrangement = Arrangement.SpaceEvenly, modifier = Modifier.fillMaxWidth()) {
        TextButton(onClick = onChooseAnother, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.choose_another))
        }
        if (onDemo != null) {
            TextButton(onClick = onDemo, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.demo_drive))
            }
        }
    }
}
