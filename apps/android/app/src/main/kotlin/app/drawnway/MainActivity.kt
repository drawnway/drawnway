package app.drawnway

import android.app.Activity
import android.app.LocaleManager
import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import android.speech.tts.TextToSpeech
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import app.drawnway.core.CoreException
import app.drawnway.core.QrSquares
import app.drawnway.core.qrSquares
import app.drawnway.core.routeAsGpx
import app.drawnway.core.routeFileExtension
import app.drawnway.ui.CheckActions
import app.drawnway.ui.DrawingOr
import app.drawnway.ui.DrawingPlaces
import app.drawnway.ui.DrawnwayTheme
import app.drawnway.ui.DriveScreen
import app.drawnway.ui.LibraryActions
import app.drawnway.ui.LinkTooLongDialog
import app.drawnway.ui.LocalDarkTop
import app.drawnway.ui.MenuActions
import app.drawnway.ui.OfflineActions
import app.drawnway.ui.Opening
import app.drawnway.ui.QuickStarts
import app.drawnway.ui.RefusedOr
import app.drawnway.ui.RegionActions
import app.drawnway.ui.ReplaceRouteDialog
import app.drawnway.ui.RouteQrDialog
import app.drawnway.ui.TripWindowOr
import app.drawnway.ui.UnlockDialog
import app.drawnway.ui.Welcome
import app.drawnway.ui.blocksTheApp
import app.drawnway.ui.during
import app.drawnway.ui.isDark
import app.drawnway.ui.leaveTrip
import app.drawnway.ui.rememberNight
import app.drawnway.ui.rememberPowerSaving
import app.drawnway.ui.rememberTunnel
import app.drawnway.ui.rememberVoicePackActions
import app.drawnway.ui.rememberWelcome
import app.drawnway.ui.sampleAction
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.IOException
import java.nio.ByteBuffer
import java.time.ZoneId

/** Whether the opening was shown since the app process began. A rebuilt screen does not show it again. */
private var openedBefore = false

/** The single screen: it hosts [DriveScreen] and owns what only an activity can do. */
class MainActivity : ComponentActivity() {
    private val binding: DriveViewModel by viewModels()
    private val refusedList: RefusedListViewModel by viewModels()

    /** The language this activity was built with. A different choice rebuilds it. */
    private var shownLanguage: AppLanguage? = null

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        shownLanguage = PreferenceStore(newBase).read().language
        // An override and not a fixed context: the system merges it into every later
        // configuration, so night mode still reaches the screen and the language stays.
        languageOverride(shownLanguage)?.let(::applyOverrideConfiguration)
    }

    /** A route file another app handed over, waiting for the session to open it. */
    private var handedOver by mutableStateOf<Uri?>(null)

    /** The saved route a planned drive asks for, waiting for the session to open it. */
    private var plannedRoute by mutableStateOf<String?>(null)
    private val shortcuts by lazy { RouteShortcuts(this) }

    /** A place another app handed over, as text, waiting to be shown. */
    private var handedPlace by mutableStateOf<String?>(null)

    /** What a quick settings tile asked for, until the driver answers. */
    private var quickStart by mutableStateOf<QuickStart?>(null)

    /** A saved route whose line did not fit a link, to be offered as a file instead. */
    private var tooLongForLink by mutableStateOf<String?>(null)

    /** The code of a route, shown until it is closed. */
    private var routeCode by mutableStateOf<QrSquares?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        placeTextOf(intent)?.let { handedPlace = it }
        quickStartOf(intent)?.let { quickStart = it }
        plannedRouteOf(intent)?.let { plannedRoute = it }
        // Coming back from the launcher brings no file, and must not drop one that waits.
        routeFileOf(intent)?.let { handedOver = it }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_HANDED_OVER, handedOver?.toString())
        outState.putString(KEY_HANDED_PLACE, handedPlace)
        outState.putString(KEY_PLANNED_ROUTE, plannedRoute)
    }

    /** Hands a copy of a saved route to the app the user picks, as it was imported or as GPX. */
    private fun share(
        session: DriveSession,
        id: String,
        asGpx: Boolean,
    ) {
        lifecycleScope.launch {
            val copy = session.shelf.export(id) { if (asGpx) gpxOf(it) else extensionOf(it) to it }
            if (copy == null) {
                session.startFailed(Problem.Other)
                return@launch
            }
            val send =
                Intent(Intent.ACTION_SEND)
                    .setType(if (asGpx) "application/gpx+xml" else "application/octet-stream")
                    .putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(this@MainActivity, "$packageName.files", copy))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(send, getString(R.string.share)))
        }
    }

    /** Hands the trip history to the app the driver picks, as a file a spreadsheet opens. */
    private fun shareTrips(session: DriveSession) {
        lifecycleScope.launch {
            val copy = session.history.sharedCopy(cacheDir, ZoneId.systemDefault())
            if (copy == null) {
                session.startFailed(Problem.Other)
                return@launch
            }
            val send =
                Intent(Intent.ACTION_SEND)
                    .setType("text/csv")
                    .putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(this@MainActivity, "$packageName.files", copy))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(send, getString(R.string.share)))
        }
    }

    private fun shareText(text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        // This app takes shared text too, and it is the one sharing.
        val chooser =
            Intent.createChooser(send, getString(R.string.share)).putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(componentName))
        // Offered during a trip too. The list of apps opening is not the driver leaving this
        // one, which on older versions would fold it into the small window behind the list.
        startActivity(chooser.addFlags(Intent.FLAG_ACTIVITY_NO_USER_ACTION))
    }

    /** Opens the screen of the speech engine where a voice is downloaded. */
    private fun installVoice() {
        try {
            startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA))
        } catch (_: ActivityNotFoundException) {
            Log.i(TAG, "The speech engine has no screen to install a voice")
        }
    }

    private fun libraryActions(
        session: DriveSession,
        onResume: (TripMarker) -> Unit,
        startNow: (String) -> Unit,
    ) = LibraryActions(
        startNow = startNow,
        open = { session.open(RouteSource.Saved(it)) },
        openReversed = { session.open(RouteSource.Saved(it, reversed = true)) },
        share = { share(session, it, asGpx = false) },
        shareGpx = { share(session, it, asGpx = true) },
        shareLink = { id -> lifecycleScope.launch { shareRouteLink(session, id, ::shareText, { tooLongForLink = id }) } },
        shareCode = { id ->
            val show = { link: String -> qrSquares(link)?.let { routeCode = it } ?: run { tooLongForLink = id } }
            lifecycleScope.launch { shareRouteLink(session, id, show, { tooLongForLink = id }) }
        },
        change = session.drawing::change,
        wayTo = { id, reversed ->
            // The drawing takes the screen only with no route open.
            val open =
                session.state.value.route
                    ?.let { route -> route.id?.let { RouteSource.Saved(it, route.reversed, route.corrected) } }
            session.closeRoute()
            // Left with nothing made of it, the route that was open is there again.
            session.drawing.wayTo(id, reversed) { if (open != null && session.places.isFree) session.open(open) }
        },
        resume = {
            session.state.value.resumable
                ?.let(onResume)
        },
        putOffTrip = session.told::putOffTrip,
        putOffUsual = session.told::putOffUsual,
        rename = session.shelf::rename,
        delete = { id ->
            session.deleteRoute(id)
            shortcuts.routeDeleted(id)
        },
        pin =
            { id: String ->
                session.state.value.saved
                    .firstOrNull { it.id == id }
                    ?.let(shortcuts::add)
                session.shelf.settle(setOf(id))
            }.takeIf { shortcuts.supported },
        folders = folderActions(session.shelf),
        tools = session.routeTools.actions,
        keepOffline = { session.routeMaps.keep(it) },
        dropOffline = session.routeMaps::drop,
        close = {
            // Another way being asked for goes with the route, or it would keep the next question waiting.
            if (session.state.value.route != null) session.roadTrips.giveUp()
            session.closeRoute()
        },
        keepDriven = session.drivenWay::keep,
        draw = session.drawing::start,
        line = session.extras.actions,
        check =
            session.routeCheck.let {
                CheckActions(it::check, it::recalculate, it::keep, it::askAgain, it::show, it::focus, it::aroundZone)
            },
    )

    /**
     * Makes the screen speak [language]. From Android 13 the system keeps a language for each
     * app and rebuilds the activity when it changes. Before that, the activity rebuilds itself.
     */
    private fun show(language: AppLanguage?) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            recreate()
            return
        }
        val manager = getSystemService(LocaleManager::class.java)
        val wanted = language?.let { LocaleList.forLanguageTags(it.tag) } ?: LocaleList.getEmptyLocaleList()
        // Setting what the system already has changes nothing, so nothing would rebuild the screen.
        if (manager.applicationLocales == wanted) recreate() else manager.applicationLocales = wanted
    }

    /**
     * Takes the language set for this app in the system settings, where Android 13 and later
     * offer it. The first time, the choice already made in the app is given to the system.
     */
    private fun followSystemLanguage(session: DriveSession) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val store = PreferenceStore(this)
        if (store.languageHandedOver) {
            val chosen = appLanguageOf(getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags())
            if (chosen != session.state.value.preferences.language) session.chooseLanguage(chosen)
        } else {
            store.languageHandedOver = true
            val inSystem = appLanguageOf(getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags())
            when {
                shownLanguage != null -> show(shownLanguage)

                // Set in the system before the app ever chose: the voice follows it from now, not from the next start.
                inSystem != null -> session.chooseLanguage(inSystem)
            }
        }
    }

    private var opening by mutableStateOf(false)

    /** How many screens dark at their top are over the map. The menu closes as one it leads to opens, in any order. */
    private var darkScreens by mutableIntStateOf(0)

    /** Whether the system bars lie over something dark, as the launch screen is. */
    private var darkBars = true

    /** The same of the top one alone, dark too under the title of a screen of its own. */
    private var darkTop = true

    /**
     * The icons of the system bars, readable over the theme the user chose, which can be another
     * than the device's. One style for every call: the system asks the first one again each time
     * the phone turns or its night mode changes, and one with an answer of its own would win.
     */
    private val bars = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkBars }
    private val topBar = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTop }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Only a fresh start reads the intent. A rebuilt screen keeps the file still waiting.
        handedOver = if (savedInstanceState == null) routeFileOf(intent) else savedInstanceState.getString(KEY_HANDED_OVER)?.let(Uri::parse)
        handedPlace = if (savedInstanceState == null) placeTextOf(intent) else savedInstanceState.getString(KEY_HANDED_PLACE)
        plannedRoute = if (savedInstanceState == null) plannedRouteOf(intent) else savedInstanceState.getString(KEY_PLANNED_ROUTE)
        if (savedInstanceState == null) quickStart = quickStartOf(intent)
        // Once for each start of the app, and only when the driver opened it with nothing in hand.
        opening = savedInstanceState == null && !openedBefore && !isHanded && quickStart == null
        openedBefore = true
        enableEdgeToEdge(topBar, bars)
        setContent {
            val connected by binding.service.collectAsStateWithLifecycle()
            var covered by remember { mutableStateOf(opening) }
            connected?.let {
                if (!covered ||
                    !opening
                ) {
                    CompositionLocalProvider(LocalDarkTop provides { dark -> darkScreens += if (dark) 1 else -1 }) { Screen(it) }
                }
            }
            if (opening) {
                Opening(ready = connected != null, onDrawn = { covered = false }, onDone = { opening = false })
                LaunchedEffect(connected) {
                    // A trip under way is never covered.
                    connected?.session?.state?.first { it.phase == Phase.Driving } ?: return@LaunchedEffect
                    opening = false
                }
            }
        }
    }

    @Composable
    private fun Screen(service: NavigationService) {
        val session = service.session
        LaunchedEffect(session) {
            followSystemLanguage(session)
            session.syncLanguage()
        }
        // Started covers the floating window too, so nothing drops over either.
        LifecycleStartEffect(session) {
            session.onScreen.value = true
            onStopOrDispose { session.onScreen.value = false }
        }
        val state by session.state.collectAsStateWithLifecycle()
        // The screen text is read through the activity's resources, built for one language.
        LaunchedEffect(state.preferences.language) {
            if (state.preferences.language != shownLanguage) show(state.preferences.language)
        }
        val night = rememberNight(session.drive, state.route?.line?.firstOrNull(), state.preferences.theme == ThemeChoice.Daylight)
        val dark =
            state.preferences
                .isDark(isSystemInDarkTheme(), night, state.phase == Phase.Driving, rememberTunnel(session.drive), rememberPowerSaving())
        val list = refusedList.editorOf(session)
        val listScreen by list.screen.collectAsStateWithLifecycle()
        val titled = darkScreens > 0 || (listScreen != null && state.phase != Phase.Driving)
        LaunchedEffect(dark, opening, titled) {
            // The opening is dark in both themes, and so is the title of a screen of the list.
            darkBars = dark || opening
            darkTop = darkBars || titled
            enableEdgeToEdge(topBar, bars)
        }
        DrawnwayTheme(dark = dark, clearColors = state.preferences.clearColors) {
            // Outside the window below: in it the screen stays on and over the lock all the same.
            DrivingWindow(state)
            UnlockDialog(session.backups.unlock)
            TripWindowOr(this, state, session.drive) {
                val places =
                    remember(session) {
                        DrawingPlaces(
                            placeActions(this@MainActivity, session, ::shareText, ::areaName),
                            { session.places.read(it) },
                            session.extras.actions.heights,
                        )
                    }
                DrawingOr(session.drawing, state, handedToDrawing(), places) {
                    RefusedOr(
                        list,
                        state,
                        handedOver = isHanded,
                        onAllowPhoneVoice = { session.choose { it.copy(phoneVoice = true) } },
                    ) { Main(service, state) }
                }
            }
        }
    }

    private val isHanded get() = handedOver != null || handedPlace != null || plannedRoute != null

    private fun forgetRoute() {
        handedOver = null
        plannedRoute = null
    }

    /** Refuses what another app handed over while a route is drawn. Null with nothing handed over. */
    private fun handedToDrawing(): (() -> Unit)? =
        if (!isHanded) {
            null
        } else {
            {
                forgetRoute()
                handedPlace = null
            }
        }

    /** The app itself: the terms before anything else, then the map with its panel and the tour over it. */
    @Composable
    private fun Main(
        service: NavigationService,
        state: UiState,
    ) {
        val session = service.session
        val welcome = rememberWelcome()
        // Nothing of the app is reachable before the terms are agreed to, a file handed
        // over by another app included: it waits.
        welcome.step?.takeIf { it.blocksTheApp() }?.let { step ->
            Welcome(
                step,
                welcome,
                state.preferences.language,
                session::chooseLanguage,
                onLookups = { allowed -> session.choose { it.copy(onlineLookups = allowed) } },
            )
            return
        }
        HandedOverFile(session, state.phase, state.route != null || state.plan.destination != null)
        RouteQrDialog(routeCode) { routeCode = null }
        LinkTooLongDialog(tooLongForLink, { tooLongForLink = null }) { share(session, it, asGpx = false) }
        HandedOverPlace(handedPlace ?: session.places.waiting, state.phase, session.places) { handedPlace = null }
        val startNavigation = navigationStartAction(service)
        // A demo asked for and then given up (a permission refused, a dialog closed) must not
        // turn the next real start into one.
        val startAs = { demo: Boolean, free: Boolean ->
            // The sample is never driven for real, not even after a demo that was given up.
            session.demoNext = demo || state.route?.sample == true
            session.freeNext = free
            startNavigation()
        }
        val startTrip = { startAs(false, false) }
        val record = {
            session.recordNext = getString(R.string.record_name, momentText())
            startAs(false, true)
        }
        val drive = {
            session.recordNext = null
            startAs(false, true)
        }
        val resume = resumeAction(session, state, startTrip)
        val sample = sampleAction(session.sample, lifecycleScope) { startAs(true, false) }
        val menu = menuActions(session, welcome::learn, sample)
        val startNow = startNowAction(session, state, startTrip)
        val library = remember(session, resume, startNow) { libraryActions(session, resume, startNow) }
        LaunchedEffect(state.saved) { shortcuts.follow(state.saved) }
        FollowWidgets(state)
        QuickStarts(state.phase, quickStart, session::closeRoute, record, drive) { quickStart = null }
        val openRoute = openRouteAction(session)
        val tour = welcome.step.during(state.phase)
        DriveScreen(
            state = state,
            drive = session.drive,
            onOpenRoute = openRoute,
            library = library,
            menu = menu,
            places = remember(session) { placeActions(this@MainActivity, session, ::shareText, ::areaName) },
            onStart = startTrip,
            onFreeDrive = drive,
            onRecord = record,
            onDemo = { startAs(true, false) },
            trip = remember(service, session) { tripActions(service, ::shareText) },
            nearby = remember(session) { nearbyActions(session.nearby, session.rest, session.roadTrips) },
            onGoNow = goNowAction(session, state) { demo -> startAs(demo, false) },
            // Under the tour the app stays as it was, map and menu, but out of reach of a
            // screen reader too.
            modifier = if (tour == null) Modifier else Modifier.clearAndSetSemantics { },
        )
        tour?.let { Welcome(it, welcome, state.preferences.language, session::chooseLanguage, openRoute, sample) }
    }

    /** A name for the part of the map on screen that tells it from one kept another day. */
    private fun areaName(): String = "${getString(R.string.offline_area)}, ${momentText()}"

    /** Opens a file another app handed over. One that arrives during a trip or a load waits. */
    @Composable
    private fun HandedOverFile(
        session: DriveSession,
        phase: Phase,
        hasRoute: Boolean,
    ) {
        val free = phase != Phase.Loading && phase != Phase.Driving
        // Another app can send a file at any time. It never takes the place of a route the
        // driver has open without being asked.
        // That also holds after arriving, where the route and the trip's totals still show.
        val asks = free && hasRoute
        val uri = handedOver
        val planned = plannedRoute
        val read = remember(uri, planned) { planned?.let { Handed.Route(RouteSource.Saved(it)) } ?: uri?.let(::handed) }
        // The file waits until the session takes it: a load that started meanwhile refuses it.
        val take = { if (read is Handed.Route && session.open(read.source)) forgetRoute() }
        if (read is Handed.Route && asks) ReplaceRouteDialog(onOpen = take, onDismiss = ::forgetRoute)
        LaunchedEffect(session, read, free, asks) {
            if (read is Handed.Unread) {
                session.startFailed(read.problem)
                forgetRoute()
            } else if (free && !asks) {
                take()
            } else if (read is Handed.Route && phase == Phase.Driving) {
                session.told.tell(Note.RouteWaits)
            }
        }
    }

    /**
     * Takes a trip up again: opens its route and starts as soon as it is read. A route that
     * can no longer be read ends the offer, so a later route is not started by itself.
     */
    @Composable
    private fun resumeAction(
        session: DriveSession,
        state: UiState,
        start: () -> Unit,
    ): (TripMarker) -> Unit {
        // The route the driver agreed to take up, as its id and direction.
        var resuming by rememberSaveable { mutableStateOf<String?>(null) }
        LaunchedEffect(resuming, state.phase) {
            val accepted = resuming
            if (accepted == null || state.phase == Phase.Loading) return@LaunchedEffect
            resuming = null
            // Only that route starts by itself. Another one that got ready meanwhile waits for Start.
            if (state.phase == Phase.Ready && state.route?.resumeKey() == accepted) {
                session.takenUpNext.set(true)
                start()
            } else {
                session.forgetTrip()
            }
        }
        return remember(session) {
            { marker ->
                // The offer may have sat on the screen until the trip got too old to take up.
                if (marker.freshAt(System.currentTimeMillis())) {
                    session.told.takeUp(marker)
                    // A place needs no file read: it is the destination again at once.
                    val opening =
                        marker.place?.let(session.places::headFor)
                            ?: session.open(RouteSource.Saved(marker.routeId, marker.reversed, marker.corrected))
                    if (opening) resuming = marker.resumeKey()
                } else {
                    session.forgetTrip()
                }
            }
        }
    }

    @Composable
    private fun menuActions(
        session: DriveSession,
        learn: () -> Unit,
        demo: () -> Unit,
    ): MenuActions {
        val save =
            rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
                if (uri != null) session.backups.save(uri)
            }
        val restore =
            rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) session.backups.restore(uri)
            }
        val voicePacks = rememberVoicePackActions(session.voicePacks, session.voiceStudio)
        return remember(session, save, restore, voicePacks, learn, demo) {
            MenuActions(
                // The screen is rebuilt in the new language once the choice is stored.
                chooseLanguage = session::chooseLanguage,
                change = session::choose,
                installVoice = ::installVoice,
                voices = session.voiceChoices,
                sampleVoice = session.sampleVoice,
                saveBackup = { save.launch(BACKUP_NAME) },
                // Some file apps give a zip no type, so a plain file can be picked too.
                restoreBackup = { restore.launch(arrayOf("application/zip", "application/octet-stream")) },
                backupProgress = session.backups.progress,
                forgetMissed = session.missed::forget,
                forgetLearned = session.learned::forget,
                clearTrips = { session.history.clear(cacheDir) },
                removeTrip = { session.history.remove(it, cacheDir) },
                clearRoutes = { shortcuts.deleteAll(session) },
                clearRecent = { session.places.clearRecent() },
                exportTrips = { shareTrips(session) },
                saveTrips = { saveTrips(this, session, it) },
                planned = plannedActions(this, session),
                learn = learn,
                demo = demo,
                offline =
                    OfflineActions(
                        downloadArea = { session.maps.downloadVisible(areaName()) },
                        downloadRoute = {
                            session.state.value.route
                                ?.id
                                ?.let({ session.routeMaps.keep(it) })
                        },
                        delete = { ids -> session.maps.kept.delete { id, _ -> id in ids } },
                        again = session.maps::again,
                        cancel = { session.maps.cancel() },
                        regions =
                            with(session.regions) {
                                RegionActions(state, ::refresh, ::download, ::downloadAll, ::pause, ::delete, ::at, ::outlines)
                            },
                    ),
                mapMoved = {
                    session.maps.visible = it
                    session.regions.watch(it)
                },
                tracker = session.tracker.actions,
                recording = session.recorder.actions,
                cloud = session.cloudBackup.actions,
                folderCopy = session.folderCopy.actions,
                voicePacks = voicePacks,
                ownAlerts = session.ownAlerts.actions,
            )
        }
    }

    /** While driving: the screen stays on, and back leaves the trip running instead of ending it. */
    @Composable
    private fun DrivingWindow(state: UiState) {
        val driving = state.phase == Phase.Driving
        val overLockScreen = state.preferences.overLockScreen
        // A paused trip has nothing to show in a small window.
        val floating = !state.paused && state.preferences.floatingWindow
        DisposableEffect(driving) {
            if (driving) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        }
        // The lock is not removed: the trip is drawn over it, and leaving the app asks for it.
        DisposableEffect(driving, overLockScreen) {
            showOverLock(driving && overLockScreen)
            onDispose { showOverLock(false) }
        }
        BackHandler(enabled = driving) { leaveTrip(floating) }
    }
}

private fun Activity.showOverLock(show: Boolean) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
        setShowWhenLocked(show)
    } else if (show) {
        // Android 8.0 has only the window flag for it.
        @Suppress("DEPRECATION")
        window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
    } else {
        @Suppress("DEPRECATION")
        window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
    }
}

private const val TAG = "MainActivity"
private const val BACKUP_NAME = "drawnway-backup.zip"
private const val KEY_HANDED_OVER = "handed_over"
private const val KEY_HANDED_PLACE = "handed_place"
private const val KEY_PLANNED_ROUTE = "planned_route"

/**
 * The file or route link in an intent that opens or shares one with this app, or null. Of
 * files only content addresses are taken: a path could point at the app's own private files.
 */
private fun routeFileOf(intent: Intent?): Uri? {
    val uri =
        when (intent?.action) {
            Intent.ACTION_VIEW -> {
                intent.data
            }

            Intent.ACTION_SEND -> {
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    ?: sharedRouteLink(intent.getCharSequenceExtra(Intent.EXTRA_TEXT))?.let(Uri::parse)
            }

            else -> {
                null
            }
        }
    // Reopened from the recent apps list, the system sends the old intent again: its file was
    // taken the first time and the permission to read it is gone.
    val replayed = intent != null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
    return uri?.takeIf { !replayed && (it.scheme == ContentResolver.SCHEME_CONTENT || isRouteLink(it.scheme, it.host)) }
}

/** The core reads a file without copying it, which needs a direct buffer. */

private fun direct(bytes: ByteArray): ByteBuffer {
    val buffer = ByteBuffer.allocateDirect(bytes.size).put(bytes)
    buffer.flip()
    return buffer
}

private fun extensionOf(bytes: ByteArray): String = routeFileExtension(direct(bytes))

/** The route written again as GPX. A file the core cannot read is one that cannot be shared. */
private fun gpxOf(bytes: ByteArray): Pair<String, ByteArray> =
    try {
        "gpx" to routeAsGpx(direct(bytes))
    } catch (e: CoreException) {
        throw IOException("the route could not be written as GPX", e)
    }
