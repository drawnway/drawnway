package app.drawnway

import android.app.Application
import android.content.res.Resources
import android.location.Location
import android.os.SystemClock
import android.util.Log
import app.drawnway.core.Core
import app.drawnway.core.CoreEvent
import app.drawnway.core.CoreException
import app.drawnway.core.DriveNotice
import app.drawnway.core.DriveState
import app.drawnway.core.Language
import app.drawnway.core.LocationFix
import app.drawnway.core.Point
import app.drawnway.core.Talk
import app.drawnway.core.Units
import app.drawnway.core.Update
import app.drawnway.nav.DemoDrive
import app.drawnway.nav.LastSeen
import app.drawnway.nav.LocationSource
import app.drawnway.nav.PhoneRouter
import app.drawnway.nav.RoadService
import app.drawnway.nav.Speaker
import app.drawnway.nav.VoiceCatalog
import app.drawnway.nav.VoiceFetch
import app.drawnway.nav.VoiceOption
import app.drawnway.nav.herePoint
import app.drawnway.nav.lowestLimit
import app.drawnway.nav.roadServiceOf
import app.drawnway.nav.use
import app.drawnway.nav.valhalla
import app.drawnway.nav.whyNotListening
import app.drawnway.nav.whyNowhere
import app.drawnway.region.PhoneMap
import app.drawnway.region.RegionFiles
import app.drawnway.region.Regions
import app.drawnway.voice.NoteVoices
import app.drawnway.voice.Recorded
import app.drawnway.voice.VoiceOut
import app.drawnway.voice.VoicePackStore
import app.drawnway.voice.VoicePacks
import app.drawnway.voice.knownClipIds
import app.drawnway.voice.voiceStudioOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.EmptyCoroutineContext

private const val TAG = "DriveSession"

/** Matches the path in `res/xml/shared_files.xml`. */
private const val SHARED_FOLDER = "shared"

private const val UNKNOWN_ACCURACY_M = 50.0
private const val NANOS_PER_MILLI = 1_000_000

/**
 * Where the work runs. [core] is one thread that owns the core, so inputs reach it in the order
 * they happened. The Default dispatcher has no work here: the CPU-bound work in this app is the
 * drawing and the route geometry, which take their own dispatcher where they run.
 */
class DriveDispatchers(
    val io: CoroutineDispatcher = Dispatchers.IO,
    val main: CoroutineDispatcher = Dispatchers.Main,
    val core: CoroutineDispatcher = Executors.newSingleThreadExecutor { Thread(it, "dw-core") }.asCoroutineDispatcher(),
    /** For work that only computes, such as checking a file, so it does not hold the core's thread. */
    val compute: CoroutineDispatcher = Dispatchers.Default,
)

/**
 * Carries inputs to the core and does what the core asks. No navigation decision is made
 * here: this class only moves data between the platform and the core.
 */
internal class DriveSession(
    private val application: Application,
    private val scope: CoroutineScope,
    initialPreferences: Preferences,
    private val dispatchers: DriveDispatchers = DriveDispatchers(),
    private val clock: () -> ULong = ::elapsedMillis,
) : AutoCloseable {
    private val preferenceStore = PreferenceStore(application)
    private val wallClock: () -> Long = System::currentTimeMillis
    private val arrivalHold = ArrivalHold(wallClock)
    private val _state = MutableStateFlow(UiState(preferences = initialPreferences, smallWindows = application.hasSmallWindows()))
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val _drive = MutableStateFlow<DriveState?>(null)

    /** The position, the next turn and the distance left. Null outside a trip and before the first fix. */
    val drive: StateFlow<DriveState?> = _drive.asStateFlow()

    /** Whether the app is in front of the driver, full screen or in its floating window. */
    val onScreen = MutableStateFlow(false)

    /** Whether the car screen shows the trip. */
    val onCarScreen = MutableStateFlow(false)

    /** Keeps the phase and the position in step when the screen reads both. */
    private val tripLock = Any()

    private val voice = VoiceWatch(_state, Locale.getDefault().toLanguageTag())

    /** Counts the trips, so what the core answers for one that ended is not taken for the next. */
    private val tripNumber = AtomicInteger()

    /** The trip whose arrival was written to the history and the parked place. Core thread only. */
    private var arrivalKept = 0

    val parked = ParkedCar(application, _state)
    private val location = LocationSource(application, onListening = parked::watch)
    private val demo = DemoDrive(scope, dispatchers.main, clock)

    /** Set before a start to have the route drive itself that once, with no GPS. */
    @Volatile
    var demoNext = false

    /** The name the way of the next drive with no route is kept under. Null for one that is only driven. */
    @Volatile
    var recordNext: String? = null

    /** The next start is a drive with no route. */
    var freeNext = false

    /** The next trip is one taken up again after the app was closed on the way. Read once, by that trip. */
    val takenUpNext = AtomicBoolean(false)

    /** The routes kept in the app. Its changes show up in [state]. */
    val shelf =
        RouteShelf(
            RouteLibrary(File(application.filesDir, "routes")),
            scope,
            dispatchers.io,
            _state,
            File(application.cacheDir, SHARED_FOLDER),
        ).apply { forgetOldShared() }
    private val speech = TripSpeech()

    /**
     * For the end of a trip: the stop sent to the core and the line written to the history. The
     * scope given to this class is cancelled when the service goes, which is right after a trip
     * is ended from the notification, and work cancelled there is a trip missing from the history.
     * This one is never cancelled: what runs in it is short and ends by itself.
     */
    private val lasting = CoroutineScope(SupervisorJob() + dispatchers.io)

    /** The trips driven. Its changes show up in [state]. */
    val history = TripHistory(TripLog(File(application.filesDir, "trips.tsv")), lasting, dispatchers.io, _state, wallClock)
    private val alerts = TripAlerts(application)

    private val regionFiles = RegionFiles.of(application)

    /** The parts of the map kept on the device. Used from the main thread. */
    val maps =
        OfflineMaps(
            application,
            _state,
            BuildConfig.MAP_STYLE_DAY,
            scope,
            dispatchers.main,
            PhoneMap(regionFiles.ready, regionFiles.basics),
        )

    /** The regions kept whole on the device. */
    val regions =
        Regions(application, regionFiles, scope, dispatchers.io, _state.map { it.preferences.regionsUpdated }) {
            herePoint(application, approximate = true) ?: maps.visible?.middleWhenClose()
        }
    val learned = LearnedTrips(application, _state, wallClock)
    val missed = MissedTurns(application, _state, clock) { call -> onCore(call = call) }
    val tracker = trackerFor(application, _state, scope, dispatchers.io)

    /** One lane for what the places publish, so that the last change is the one that stays. */
    private val placeWork = dispatchers.io.limitedParallelism(1)

    val places =
        Places(
            application,
            _state,
            near = { maps.visible?.middleWhenClose() },
            background = { work -> lasting.launch(placeWork) { work() } },
        )

    private val phoneRouter = PhoneRouter(regionFiles.ready::roadsFor, application::valhalla, scope, dispatchers.io)

    val roadService = roadServiceOf(dispatchers.io, clock, phoneRouter)

    /** Whether anything can answer a question about roads: the network, or a region kept here. */
    private val roadsReachable = { application.isOnline() || !regionFiles.ready.isEmpty }

    /** Places by name, from free public services. */
    val roads = roadsByName(_state, roadService, regionFiles.ready, dispatchers) { maps.visible?.middleWhenClose() }

    /** The limits of some hours and the low emission zones along the open route. */
    private val roadRules = roadRulesKeeper(_state, dispatchers, roadService, { core }, clock, application.filesDir)

    /** The date and the local clock, for the limits of some hours and the low sun. */
    private val tripClock =
        TripClock(application, wallClock) { unixMs, offsetMin -> clock().let { now -> onCore { setClock(unixMs, offsetMin, now) } } }

    /** The roads that close at some hours, for the check of a route and for a drive with none. */
    private val closedRoads = closedRoadsOf(application.filesDir, dispatchers.io, _state, wallClock) { roadService.file(it).bytes }
    private val closedAround = closedAroundOf(scope, closedRoads, dispatchers, { core }, _state, clock)
    private val lookAround = { roadside.follow().also { closedAround.follow() } }

    /** The speed cameras and traffic lights beside the open route. */
    private val roadside =
        roadsideOf(
            _state,
            scope,
            dispatchers,
            roadService,
            roadsideCore(dispatchers.core, dispatchers.compute, { core }, clock),
            application.filesDir,
            roadRules::fetch,
        )

    private val matchLine = matchInPieces(roadService::match, nativeJoin(dispatchers.compute))

    /** The speed limits along the open route, for the sign shown while driving. */
    private val roadLimits =
        roadLimitsOf(_state, scope, dispatchers, roadsReachable, { core }, clock, application.filesDir, shelf::counted) {
            matchLine(it).bytes
        }

    private val noteVoices = NoteVoices(application, scope, dispatchers.io) { text, file -> voicePacks.play(text, listOf(file)) }

    /** Reads route files. Also used to bring routes back from a backup. */
    val loader = application.routeLoader(_state, scope, dispatchers, shelf, noteVoices.sounds, { planned.plans.value }) { core }
    val manyRoutes = manyRoutesOf(_state, scope, loader, dispatchers.compute)

    /** Asks again for what lies along the route shown. With no route both stop what they were asking. */
    private val refreshRoads = {
        roadside.refresh()
        roadLimits.refresh()
    }

    private val followRoute: (LoadedRoute, Boolean) -> Unit = { route, rerouted ->
        preferenceStore.tripMarker = tripMarkerOf(route, wallClock(), _state.value.closed)
        val now = clock()
        onCore { followLoadedRoute(now, rerouted) }
        refreshRoads()
    }

    private val swapRoute =
        RouteSwap(_state, loader.fetching(dispatchers.io), followRoute, { open(it) }, ::closeRoute) { id -> deleteRoute(id) }

    val avoidedRoads = KeptAvoided(application, _state)
    private val offRefused = OffRefused({ state.value.refusedNow() })

    private val lastSeen = LastSeen(clock = clock)

    /** The way to a place along the roads, through the driver's stops. */
    val roadTrips =
        RoadTrips(
            _state,
            scope,
            roadService,
            // On the way the position is known already. A new one would take seconds the driver does not have.
            here = { lastSeen.point() ?: herePoint(application) },
            open = ::open,
            replace = swapRoute::take,
            drop = { id -> deleteRoute(id) },
            kept = avoidedRoads,
            choose = ::choose,
            offRefused = offRefused,
            compute = dispatchers.compute,
            heading = { withContext(dispatchers.core) { core?.offRouteHeading() } },
            leaving = ::leavingNow,
            whyNowhere = location::whyNowhere,
        )

    private val drafts = DrawingDrafts(File(application.filesDir, "drawing.draft"), dispatchers)

    /** The route the driver draws by tapping the map. */
    val drawing =
        RouteDrawing(
            scope,
            dispatchers.main,
            roadLegs(_state, roadService, offRefused, dispatchers.compute),
            drawingFiles(_state, loader, dispatchers.compute, ::open) { id ->
                // What was asked for along the old line goes, and its map is made again.
                withContext(dispatchers.io) { forgetAskedFor(application.filesDir, id) }
                if (state.value.maps.any { it.route?.routeId == id }) routeMaps.keep(id, changed = true) else open(RouteSource.Saved(id))
            },
            drafts,
            startArea = { maps.visible },
            waysOf = legWays(_state, roadService, offRefused, dispatchers.compute),
        )

    /** The way of the last drive, as a route to follow again. */
    val drivenWay =
        DrivenRoutes(
            _state,
            DrivenScopes(scope, lasting, dispatchers.core, dispatchers.main),
            DrivenCore { core },
            keep = { file, name -> loader.keepDriven(file, name)?.id },
            open = { id -> open(RouteSource.Saved(id)) },
            complete = drawing::show,
            drafts = drafts,
            trip = tripNumber::get,
        )

    /** What the range of an electric car is told with, on the route before and during a drive. */
    private val charge =
        chargesOf(roadService, dispatchers.compute, roadLimits.roads, preferenceStore.chargePercent)

    /** The battery of an electric car while driving, and the way to a charger. */
    val electric: ElectricDrive =
        ElectricDrive(
            state,
            drive,
            charge,
            ElectricOutside(
                say = { clock().let { now -> onCore { sayChargeShort(now) } } },
                setStop = { on -> clock().let { now -> onCore { setChargerStop(on, now) } } },
                askWay = { wayBack.ask() },
                show = _state::showCharger,
                keep = { change -> choose { it.copy(electricCar = change(it.electricCar)) } },
                keepPercent = { preferenceStore.chargePercent = it },
            ),
            scope,
            dispatchers,
        )

    /** The way back to the route, asked for when the core says so or the driver taps. */
    val wayBack =
        WayBack(
            scope,
            dispatchers.main,
            electric.around(
                nativeWayBackCore(
                    { core },
                    dispatchers.core,
                    clock,
                    choices = { state.value.wayBackChoices() },
                    handOn = { update -> onCore { update } },
                    offRefused,
                    dispatchers.compute,
                ),
            ) { state.value.wayBackChoices() },
            drive,
            { left -> roadTrips.reroute(left) },
            { roadService.route(leavingNow(it)) },
        )

    /** The roads the driver finds closed on the way. */
    val closures =
        Closures(
            _state,
            scope,
            mark = { further -> withContext(dispatchers.core) { core?.markRoadClosed(further) } },
            stopsLeft = { _drive.value?.stopsLeft?.toInt() ?: 0 },
            keep = { closed -> preferenceStore.tripMarker = preferenceStore.tripMarker?.copy(closed = closed) },
            reroute = { left -> roadTrips.reroute(left, offClosures = true) },
        )

    private val besideRoute =
        NearbyOutside(
            ask = { query -> roadService.beside(query, byTap = true).bytes },
            remaining = { drive.value?.remainingM },
            parking = { place -> roadService.placeAt(place, languageTag = "", parking = true).bytes },
        )

    /** Fuel, charging, parking and food beside the route, asked only when the driver asks. */
    val nearby =
        Nearby(
            _state,
            scope,
            dispatchers.io,
            outside = besideRoute,
            core = nearbyCore({ core }, dispatchers.core).fittingCar({ state.value.preferences.electricCar }),
            folder = File(application.filesDir, "nearby"),
            wallClock = wallClock,
        )

    /** Where to take a break ahead, asked when the driver takes up the suggestion. */
    val rest =
        RestStops(
            _state,
            scope,
            besideRoute,
            restCore({ core }, dispatchers, wallClock),
        )

    /** The positions of the last trip, kept for a bug report when the driver wants that. */
    internal val recorder = driveRecorder(application.noBackupFilesDir, scope, dispatchers.io, _state)

    /** Drives the driver set a time for. */
    val planned = PlannedDrives(application)

    private val sayStretches = stretchesWarner(dispatchers.core, { core }, clock)

    /** The check of each route that opens, against the map and against what the driver refuses. */
    internal val routeCheck =
        RouteChecker(
            _state,
            scope,
            dispatchers.main,
            NativeCheckCore(dispatchers.compute),
            checkServices(roadsReachable, shelf, roadService, matchLine, roadLimits.roads, dispatchers.compute, closedRoads, sayStretches),
            open = { open(it) },
        )

    /** The other lines of a file, the notes on a route and the look at its junctions. */
    internal val extras =
        RouteExtras(
            _state,
            scope,
            shelf,
            { open(it) },
            dispatchers.compute,
            charge.heights::ask,
            charge,
            tollsOf({ query -> roadService.beside(query, byTap = true).bytes }, dispatchers.compute) { state.value.preferences.ownTolls },
            manyRoutes::openEachTrack,
            weatherOf(roadService, dispatchers.compute),
            noteVoices,
        ) { load -> withContext(dispatchers.core) { core?.rehearsal(load).orEmpty() } }

    /** The maps kept along whole routes. */
    private val routeKeeper =
        RouteKeeper(state, maps, scope, dispatchers.main, dispatchers.compute, online = application::isOnline)

    /** Keeps the map of a saved route, at the driver's tap, and deletes it. */
    val routeMaps = SavedRouteMaps(state, scope, dispatchers.main, routeKeeper, { open(it) }, roadside::refresh)

    internal val told = Told(_state)

    /** Removes a route from the library, its map and its plans with it. */
    val deleteRoute: (String) -> Unit = { id -> listOf(shelf::delete, routeKeeper::forget, planned::forgetRoute).forEach { it(id) } }

    /** Wakes the core when it asked to be woken and nothing else happened by then. */
    private val wake =
        WakeTimer(scope, dispatchers.core, clock) {
            val now = clock()
            onCore { tick(now) }
        }

    /** What is done with saved routes beside driving one: cut, join, compare, bring a folder. */
    internal val routeTools = routeToolsOf(shelf, loader, manyRoutes, roadService, charge.heights::ask, dispatchers.compute, _state)

    /** The holes, bumps and cameras the driver marked. */
    internal val ownAlerts =
        OwnAlerts(OwnAlertStore(File(application.filesDir, "own-alerts.tsv")), scope, dispatchers.io, _state, patienceOf(application)) {
            _drive.value
        }

    private val voiceStore = VoicePackStore(File(application.filesDir, "voices"), ::knownClipIds)

    val backups =
        Backups(
            application.contentResolver,
            application.cacheDir,
            scope,
            dispatchers,
            _state,
            shelf,
            loader,
            ::restore,
            addPlaces = { places.restore(it) },
            BackupRest(avoidedRoads, history, voiceStore, planned) { voicePacks.load() },
            BackupUnlock(folderCopyVault(application)::key),
        )

    private val speaker =
        Speaker(
            application,
            onFinished = { id, succeeded ->
                val now = clock()
                onCore(completedSpeech = id) { speechFinished(id, succeeded, now) }
            },
            onVoiceMissing = { tag -> voice.report(tag, missing = true) },
            onSpeakerRefused = { _state.update { if (it.note == null) it.copy(note = Note.SpeakerRefused) else it } },
            // A prompt in the language chosen now proves it has a voice. One that was still
            // playing in the language before it proves nothing.
            onVoiceHeard = { tag -> voice.report(tag, missing = false) },
        )

    /** Touched on the core thread only, which is why it needs no lock. */
    private var core: Core? = null

    /** Set once the core exists, so a trip is never started without one. */
    @Volatile
    private var coreReady = false

    /** The voices the driver can pick from, in the language spoken now. Asks the engine: not for the main thread. */
    val voiceChoices: suspend () -> List<VoiceOption> = {
        val preferences = _state.value.preferences
        voiceCatalog.list(coreLanguage(voice.spoken).spokenTag(), preferences.country, preferences.voiceName)
    }
    private val voiceCatalog = VoiceCatalog(application)

    /** Says a line in the voice picked, so the driver hears it. */
    val sampleVoice: (String) -> Unit = { text -> speaker.sample(text, coreLanguage(voice.spoken).spokenTag()) }

    /** The recorded voices, and the one in use in place of the speech engine. */
    val voicePacks =
        VoicePacks(
            voiceStore,
            preferenceStore,
            scope,
            dispatchers.io,
            VoiceOut(
                clipLanguage = { tag -> clock().let { now -> onCore { setVoicePackLanguage(tag?.let(::coreLanguage), now) } } },
                play = { text, files -> speaker.sample(text, coreLanguage(voice.spoken).spokenTag(), Recorded(files)) },
                chosen = { id -> scope.launch { choose { it.copy(voicePackId = id) } } },
            ),
        )

    private val copied =
        copyPrints(_state, voicePacks.state, planned.plans).flowOn(dispatchers.compute).shareIn(scope, SharingStarted.Lazily, replay = 1)

    /** The same backup in a folder of the driver, written by itself after a change. */
    internal val folderCopy = folderCopyFor(application, backups, copied, scope, dispatchers.io)

    /** The same backup on a server of the driver. */
    internal val cloudBackup = cloudBackupFor(application, backups, copied, scope, dispatchers.io)

    /** Records the driver's own voice, in the language spoken now. */
    val voiceStudio =
        voiceStudioOf(application, voicePacks, scope, dispatchers.io) { coreLanguage(voice.spoken) to state.value.preferences.coreUnits() }

    private val voiceFetch = VoiceFetch(application, scope, dispatchers.main) { on -> _state.update { it.copy(voiceDownloading = on) } }

    init {
        scope.launch { followHours(_state) }
        scope.launch { keepClosedRoads(regions, closedRoads, _state) }
        scope.launch { roadTrips.followPlaces() }
        scope.launch { combine(_state, planned.plans, UiState::usedSpares).distinctUntilChanged().collect(shelf::settle) }
        scope.launch { followPlaceHours(_state, hoursAsker(roadService, dispatchers.compute)) }
        maps.kept.load()
        places.load()
        avoidedRoads.load()
        parked.load()
        missed.load()
        learned.load()
        val tag = voice.spoken
        // Before the first trip, so the first prompt finds its voice.
        voiceFetch.fetch(coreLanguage(tag).spokenTag())
        scope.launch(dispatchers.core) {
            core = createCore(tag) { _state.update { it.copy(problem = Problem.Other) } }
            coreReady = core != null
            // No trip runs yet, so these answer with nothing to do.
            core?.follow(_state.value, clock())
        }
        val marker = preferenceStore.tripMarker?.takeIf { it.freshAt(wallClock()) }
        if (marker == null) preferenceStore.tripMarker = null else _state.update { it.copy(resumable = marker) }
        speaker.use(initialPreferences)
        voicePacks.use(initialPreferences.voicePackId)
        voicePacks.load()
        shelf.load(marker?.routeId)
        history.load()
        drawing.restore()
        // Warns where the plate may not drive on the open route. It watches the state by itself.
        watchPlate(application, _state, scope, dispatchers, plateSourcesOf(roadService, wallClock) { core })
        wayBack.follow()
        electric.follow()
        scope.tellWeather(state, drive, weatherOf(roadService, dispatchers.compute)) { onCore { setWeatherAhead(it, clock()) } }
        routeCheck.follow()
        ownAlerts.follow { onCore { setOwnAlerts(it, clock()) } }
    }

    /** The demo trip on a route that comes with the app. */
    internal val sample = SampleTrip(state, scope, application.assets, ::open, places::headFor)

    val locationEnabled: Boolean get() = location.isEnabled()

    fun hasLocationPermission(): Boolean = location.hasPermission()

    suspend fun awaitArrivalSpeech() {
        if (state.value.phase == Phase.Arrived) speech.awaitIdle()
    }

    /** Opens a picked file or a route of the library. A picked file that holds a route is kept. */
    fun open(
        source: RouteSource,
        onKept: () -> Unit = {},
    ): Boolean {
        // One load at a time, and none over a trip: two quick taps must not race to be the route.
        val before = _state.getAndUpdate { it.loading() ?: it }
        if (before.loading() == null) return false
        scope.launch(dispatchers.io) {
            val load = loader.load(source)
            if (load is RouteLoad.Loaded && load.kept) withContext(dispatchers.main) { onKept() }
            // A route that opens takes the screen from a place that was being looked at.
            _state.update { state -> state.afterRouteLoad(load).let { if (it.route != null) it.copy(place = null) else it } }
            if (load is RouteLoad.Loaded) {
                // Their state is the main thread's, as every other caller is there.
                withContext(dispatchers.main) { refreshRoads() }
            }
        }
        return true
    }

    /** Back to the list of routes. Only a route that is not being driven can be put away. */
    fun closeRoute() {
        _state.update { it.withoutRoute() }
        refreshRoads()
    }

    fun startFailed(problem: Problem) {
        _state.update { it.copy(problem = problem) }
    }

    fun start() {
        if (!_state.value.phase.canStart(freeNext)) return
        if (!coreReady) {
            _state.update { it.copy(problem = Problem.Other) }
            return
        }
        // Asked for once: the next start is along a route again unless it is asked for again.
        val free = freeNext
        freeNext = false
        val recording = recordNext.takeIf { free }
        recordNext = null
        val route = _state.value.route
        val toPlace = route?.toPlace
        // A place with no road known to it has no line a demo could drive.
        val demoLine = route?.line?.takeIf { demoNext && toPlace == null }
        demoNext = false
        val listening =
            if (demoLine != null) {
                demo.start(demoLine, { _state.value.preferences.lowestLimit(_drive.value?.roadLimit) }, located)
            } else {
                location.start { fix ->
                    val coreFix = fix.toCoreFix()
                    located(coreFix)
                    recorder.saw(coreFix, tripNumber.get())
                    parked.left.saw(coreFix)
                    if (free) lookAround()
                }
            }
        if (!listening) {
            // Both were checked before this, but either can change while the service starts.
            _state.update { it.copy(problem = location.whyNotListening()) }
            return
        }
        // A demo and a drive with no route are no trips to take up again, and leave the one offered as it is.
        val ownTrip = !free && demoLine == null
        synchronized(tripLock) {
            tripNumber.incrementAndGet()
            _state.update { it.started(demo = demoLine != null, free, recording) }
            _drive.value = null
            // Kept until the trip ends, so a trip the system closed the app under can be taken up again.
            if (ownTrip) preferenceStore.tripMarker = route?.let { tripMarkerOf(it, wallClock(), _state.value.closed) }
        }
        // Nobody went anywhere in a demo.
        if (demoLine == null) route?.let(places::wentTo)
        if (ownTrip) route?.let(learned::started)
        recording?.let(drivenWay::recording)
        tripClock.tell()
        val now = clock()
        onCore { startOfTrip(free, toPlace, takenUpNext, now) }
        roadLimits.retry()
    }

    /** Ends the trip. With [offerAgain] it can be taken up the next time the app opens. */
    fun stop(offerAgain: Boolean = false) {
        // Outside a trip only the prompt is stopped: the arrival screen stays, and so does a route
        // opened while the last prompt of the previous trip is still playing.
        val trip = tripNumber.get()
        val cut =
            synchronized(tripLock) {
                _state.value.cutShort(_drive.value?.position, parked.left.at).also {
                    if (it != null) {
                        _state.update { state -> state.stopped() }
                        _drive.value = null
                    }
                }
            }
        location.stop()
        demo.stop()
        wake.arm(null)
        val free = cut?.free == true
        if (cut?.demo != true && !free && !offerAgain) forgetTrip()
        // Ends the reading of what was around, and takes its marks off the map.
        if (free) roadside.refresh()
        val now = clock()
        onCore(within = lasting) {
            stopTrip(now).also { update ->
                // The core sums the trip up when it ends, so the totals are read after the stop,
                // and only when this stop ended it: one that arrived is in the history already.
                val totals = tripTotals()?.takeIf { cut?.demo == false }
                if (totals != null && CoreEvent.TRIP_STOPPED in update.events) {
                    history.record(totals, cut?.name)
                    parked.stopped(demo = false, cut?.goingTo, totals.distanceM, cut?.leftAt, cut?.lastSeen)
                    _state.update { it.offeringDriven(free && totals.wayDriven) }
                    cut?.recording?.let(drivenWay::recorded)
                } else if (totals?.arrived == true && arrivalKept != trip) {
                    forgetTrip(trip)
                    // The trip arrived in the core as the driver stopped it here, and its
                    // arrival was dropped as news of a trip that was over: it is kept now.
                    arrivalKept = trip
                    history.record(totals, cut?.name)
                    parked.arrived(demo = false, totals.arrivedAt, cut?.lastSeen, cut?.leftAt)
                }
            }
        }
    }

    /** Guidance goes quiet and the trip stays, for a stop or a detour the driver chose. */
    fun pause() {
        demo.pause(true)
        val now = clock()
        onCore { pauseTrip(now) }
    }

    fun resume() {
        demo.pause(false)
        val now = clock()
        onCore { resumeTrip(now) }
    }

    /** Keeps a notice of the drive closed until what it tells of is behind. */
    fun closeNotice(notice: DriveNotice) {
        val now = clock()
        onCore { closeNotice(notice, now) }
    }

    /** Says the next maneuver again or, with [following], the one after it. */
    fun repeatPrompt(following: Boolean) {
        val now = clock()
        onCore { if (following) sayWhatFollows(now) else repeatPrompt(now) }
    }

    /** Drops the trip offered again, or the record of the one that just ended, unless another than [number] is on its way by now. */
    fun forgetTrip(number: Int = tripNumber.get()) {
        synchronized(tripLock) {
            if (tripNumber.get() != number) return
            preferenceStore.tripMarker = null
            _state.update { if (it.resumable == null) it else it.copy(resumable = null, closed = emptyList()) }
        }
    }

    /** Applies a profile read from a backup, language included. */
    fun restore(values: Map<String, String>) {
        // A backup from before a choice existed leaves that choice as the driver has it now.
        choose { kept -> restoredOver(kept, values) }
        syncLanguage()
    }

    /**
     * Stores the language and tells the core, which speaks the next prompt in it. The screen
     * text changes when the activity is recreated with the new language.
     */
    fun chooseLanguage(language: AppLanguage?) {
        save { it.copy(language = language) }
        syncLanguage()
    }

    /** The voice and the pack picked in the menu, handed on only when they changed. */
    private val voiceFollows: (Preferences, Preferences) -> Unit = { before, after ->
        if (after.voiceName != before.voiceName) speaker.voiceName = after.voiceName
        if (after.voicePackId != before.voicePackId) voicePacks.use(after.voicePackId)
    }

    /** Applies a change to what the menu holds. The voice follows it at once, mid trip too. */
    fun choose(change: (Preferences) -> Preferences) {
        val before = _state.value.preferences
        save(change)
        val after = _state.value.preferences
        speaker.onPhoneSpeaker = after.output == VoiceOutput.PhoneSpeaker
        speaker.volume = after.volume.gain
        voiceFollows(before, after)
        // The charge told was of the vehicle left.
        if (after.changedVehicle(before)) charge.percent.value = USUAL_PERCENT
        coreChanges(before, after).forEach { change -> clock().let { now -> onCore { change(now) } } }
        missed.follow(before, after)
        if (after.asksOfRoadside() != before.asksOfRoadside()) roadside.refresh()
        if (after.asksOfRoads() != before.asksOfRoads()) roadLimits.refresh()
    }

    /**
     * Makes the core speak the language the screen shows. Called when the activity is created,
     * which is also what happens when the device language changes while the app is open.
     */
    fun syncLanguage() {
        val tag = _state.value.languageTag()
        places.publish()
        // The country can change with the language of the device, and the units follow it unless one was chosen.
        _state.update { it.copy(preferences = it.preferences.copy(country = deviceCountry(application))) }
        if (_state.value.preferences.units == null) {
            val units = _state.value.preferences.coreUnits()
            val at = clock()
            onCore { setUnits(units, at) }
        }
        if (!voice.speak(tag)) return
        voiceFetch.fetch(coreLanguage(tag).spokenTag())
        val now = clock()
        onCore { setLanguage(coreLanguage(tag), now) }
    }

    private fun save(change: (Preferences) -> Preferences) {
        val updated = _state.updateAndGet { it.copy(preferences = change(it.preferences)) }.preferences
        preferenceStore.write(updated)
    }

    /** A position of the trip. The clock is read here: the core thread may run this much later. */
    private val located: (LocationFix) -> Unit = { fix ->
        val now = clock()
        lastSeen.saw(fix)
        onCore { location(fix, now) }
    }

    // The generic catch is on purpose: the core is native code, and whatever it throws must end in
    // an error line on screen, never in a crash in the middle of a drive.
    @Suppress("TooGenericExceptionCaught")
    private fun onCore(
        completedSpeech: ULong? = null,
        within: CoroutineScope = scope,
        call: Core.() -> Update?,
    ) {
        val trip = tripNumber.get()
        within.launch(dispatchers.core) {
            val update =
                try {
                    core?.call()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    // Only the class is logged: the message may quote a position.
                    Log.w(TAG, "The core failed on an input (${e.javaClass.simpleName})")
                    _state.update { it.copy(problem = Problem.Other) }
                    null
                }
            if (update != null && CoreEvent.RECOVERED in update.events) Log.w(TAG, "The core started over")
            update?.let { perform(it, trip) }
            completedSpeech?.let(speech::finished)
        }
    }

    private suspend fun perform(
        update: Update,
        trip: Int,
    ) {
        update.effects.forEach { speaker.perform(it, speech, voicePacks, noteVoices.sounds) }
        // An update that was queued before the driver stopped belongs to a trip that is over,
        // also when the next trip has started since: its arrival must not end that one.
        // What the trip is, read once: by the time the main thread answers below, the next one may have started.
        val driven = _state.value
        if (driven.phase != Phase.Driving || trip != tripNumber.get()) return
        wake.arm(update.wakeAtMs)
        alerts.play(update.events, _state.value.preferences)
        // A turn taken on purpose, to a charger, is not one that was missed.
        if (CoreEvent.LEFT_ROUTE in update.events && !electric.detouring) core?.let { missed.leftRoute(it, driven.demo) }
        val arrived = CoreEvent.ARRIVED in update.events
        // Read and recorded before this coroutine waits for anything: the core sums up the trip
        // that just arrived only until the next one starts.
        val totals = if (arrived) core?.tripTotals() else null
        totals?.takeUnless { driven.demo }?.let { history.record(it, driven.route?.title) }
        if (arrived) {
            arrivalKept = trip
            parked.arrived(driven.demo, totals?.arrivedAt, _drive.value?.position, parked.left.at)
            if (!driven.demo) preferenceStore.tripMarker = null
            withContext(dispatchers.main) {
                // A trip started meanwhile has its own positions coming: they are not stopped.
                if (trip == tripNumber.get()) {
                    location.stop()
                    demo.stop()
                }
            }
        }
        synchronized(tripLock) {
            // Asked again under the lock: the trip may have ended, and the next one started,
            // while this coroutine waited for the main thread above.
            if (trip == tripNumber.get()) {
                val next = _state.updateAndGet { it.afterUpdate(update, totals) }
                _drive.value = arrivalHold.steady(update.drive.takeIf { next.phase == Phase.Driving })
            }
        }
    }

    override fun close() {
        maps.close()
        tripClock.close()
        phoneRouter.release()
        location.stop()
        demo.stop()
        // Work already queued still runs first. The last block frees what the core feeds, then
        // closes the dispatcher, which stops its thread.
        dispatchers.core.dispatch(EmptyCoroutineContext) {
            core?.close()
            core = null
            speaker.close()
            alerts.close()
            (dispatchers.core as? AutoCloseable)?.close()
        }
    }
}

/** Runs on the core thread. Starting the core can fail when its native library is missing. */
private fun createCore(
    tag: String,
    onFailure: () -> Unit,
): Core? =
    try {
        Core(tag)
    } catch (e: CoreException) {
        coreFailed(e, onFailure)
    } catch (e: LinkageError) {
        coreFailed(e, onFailure)
    }

private fun coreFailed(
    cause: Throwable,
    onFailure: () -> Unit,
): Core? {
    Log.w(TAG, "The core did not start", cause)
    onFailure()
    return null
}

private fun plateSourcesOf(
    service: RoadService,
    wallClock: () -> Long,
    core: () -> Core?,
) = PlateSources(fetch = { service.file(BuildConfig.RESTRICTIONS_URL).bytes }, core = core, wallClock = wallClock)

/** Runs on the core thread. */
private fun Core.startOfTrip(
    free: Boolean,
    toPlace: Point?,
    takenUp: AtomicBoolean,
    now: ULong,
): Update =
    when {
        free -> startFreeDrive(now)
        toPlace != null -> startTripTo(toPlace, takenUp.getAndSet(false), now)
        takenUp.getAndSet(false) -> takeUpTrip(now)
        else -> startTrip(now)
    }

private fun elapsedMillis(): ULong = SystemClock.elapsedRealtime().toULong()

internal fun Preferences.coreUnits(): Units = if (unitsInUse == UnitSystem.Imperial) Units.IMPERIAL else Units.METRIC

internal fun Preferences.coreTalk(): Talk =
    when {
        muted -> Talk.MUTE
        talk == TalkLevel.Full -> Talk.FULL
        talk == TalkLevel.Less -> Talk.LESS
        else -> Talk.ALERTS_ONLY
    }

/** The language the screen shows: the one chosen in the app, or the one of the device. */
internal fun UiState.languageTag(): String =
    preferences.language?.tag
        ?: Resources
            .getSystem()
            .configuration.locales[0]
            .toLanguageTag()

/** The core picks the closest language it speaks; English when there is none. */
internal fun coreLanguage(tag: String): Language =
    when (Locale.forLanguageTag(tag).language) {
        "pt" -> Language.PORTUGUESE_BRAZIL
        "es" -> Language.SPANISH
        "zh" -> Language.CHINESE_SIMPLIFIED
        else -> Language.ENGLISH
    }

private fun Location.toCoreFix() =
    LocationFix(
        lat = latitude,
        lng = longitude,
        accuracyM = if (hasAccuracy()) accuracy.toDouble() else UNKNOWN_ACCURACY_M,
        speedMps = if (hasSpeed()) speed.toDouble() else null,
        bearingDeg = if (hasBearing()) bearing.toDouble() else null,
        timeMs = (elapsedRealtimeNanos / NANOS_PER_MILLI).toULong(),
    )

/** The tag the core speaks a language with, which is the voice the engine is asked for. */
internal fun Language.spokenTag(): String =
    when (this) {
        Language.ENGLISH -> "en"
        Language.PORTUGUESE_BRAZIL -> "pt-BR"
        Language.SPANISH -> "es"
        Language.CHINESE_SIMPLIFIED -> "zh-CN"
    }
