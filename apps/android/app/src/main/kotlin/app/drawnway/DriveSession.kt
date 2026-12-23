package app.drawnway

import android.app.Application
import android.content.ContentResolver
import android.content.res.Resources
import android.location.Location
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import app.drawnway.core.Core
import app.drawnway.core.CoreEffect
import app.drawnway.core.CoreEvent
import app.drawnway.core.CoreException
import app.drawnway.core.DriveState
import app.drawnway.core.Language
import app.drawnway.core.LocationFix
import app.drawnway.core.Point
import app.drawnway.core.Talk
import app.drawnway.core.Units
import app.drawnway.core.Update
import app.drawnway.core.voiceClips
import app.drawnway.nav.DemoDrive
import app.drawnway.nav.LocationSource
import app.drawnway.nav.RoadService
import app.drawnway.nav.Speaker
import app.drawnway.nav.VoiceCatalog
import app.drawnway.nav.VoiceFetch
import app.drawnway.nav.VoiceOption
import app.drawnway.nav.herePoint
import app.drawnway.voice.Recorded
import app.drawnway.voice.Recorder
import app.drawnway.voice.StudioPlan
import app.drawnway.voice.VoiceOut
import app.drawnway.voice.VoicePackStore
import app.drawnway.voice.VoicePacks
import app.drawnway.voice.VoiceStudio
import app.drawnway.voice.knownClipIds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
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

    /** Keeps the phase and the position in step when the screen reads both. */
    private val tripLock = Any()

    private val voice = VoiceWatch(_state, Locale.getDefault().toLanguageTag())

    /** Counts the trips, so what the core answers for one that ended is not taken for the next. */
    private val tripNumber = AtomicInteger()

    /** The trip whose arrival was written to the history and the parked place. Core thread only. */
    private var arrivalKept = 0

    private val location = LocationSource(application)
    private val demo = DemoDrive(scope, dispatchers.main, clock)

    /** Set before a start to have the route drive itself that once, with no GPS. */
    @Volatile
    var demoNext = false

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

    /** The parts of the map kept on the device. Used from the main thread. */
    val maps = OfflineMaps(application, _state, BuildConfig.MAP_STYLE_DAY, scope, dispatchers.main)
    val parked = ParkedCar(application, _state)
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

    private val roadService =
        RoadService(
            BuildConfig.PLACE_SEARCH_URL,
            BuildConfig.ROAD_ROUTE_URL,
            BuildConfig.ROAD_POINTS_URLS.split(','),
            agent = "Drawnway/${BuildConfig.VERSION_NAME} (${BuildConfig.APPLICATION_ID})",
            io = dispatchers.io,
            clock = { clock().toLong() },
        )

    /** Places by name, from free public services. */
    val roads =
        Roads(
            _state,
            roadService,
            near = { maps.visible?.middleWhenClose() },
        )

    /** The speed cameras and traffic lights beside the open route. */
    private val roadside =
        Roadside(
            _state,
            scope,
            dispatchers.io,
            RoadsideSources(
                file = { tile -> roadService.file("${BuildConfig.ROADSIDE_DATA_URL}${tile.x}/${tile.y}.csv").bytes },
                ask = { query -> roadService.beside(query).bytes },
            ),
            core =
                RoadsideCore(
                    tiles = { withContext(dispatchers.core) { core?.roadTiles().orEmpty() } },
                    takeTiles = { load, files ->
                        withContext(dispatchers.core) {
                            try {
                                core?.setRoadTiles(load, files, clock())
                            } catch (_: CoreException) {
                                null
                            }
                        }
                    },
                    query = { withContext(dispatchers.core) { core?.roadPointsQuery() } },
                    around = { withContext(dispatchers.core) { core?.aroundDue() } },
                    takeAround = { files, at ->
                        withContext(dispatchers.core) {
                            try {
                                core?.setAroundTiles(files, at, clock())
                            } catch (_: CoreException) {
                                null
                            }
                        }
                    },
                    take = { load, answer ->
                        withContext(dispatchers.core) {
                            try {
                                core?.setRoadPoints(load, answer.direct(), clock())
                            } catch (_: CoreException) {
                                null
                            }
                        }
                    },
                ),
            File(application.filesDir, "roadside"),
            wallClock,
        )

    /** The speed limits along the open route, for the sign shown while driving. */
    private val roadLimits =
        RoadLimitsKeeper(
            _state,
            scope,
            dispatchers.io,
            online = application::isOnline,
            ask = { request -> roadService.match(request).bytes },
            core = nativeRoadLimitsCore({ core }, dispatchers.core, clock),
            folder = File(application.filesDir, "limits"),
            counted = { load, turns ->
                _state.update { s ->
                    s.route?.takeIf { it.load == load && it.turns != turns }?.let { s.copy(route = it.copy(turns = turns)) } ?: s
                }
            },
        )

    private val followRoute: (LoadedRoute) -> Unit = { route ->
        preferenceStore.tripMarker = tripMarkerOf(route, wallClock())
        val now = clock()
        onCore { followLoadedRoute(now) }
        roadside.refresh()
        roadLimits.refresh()
    }

    private val swapRoute: suspend (ByteArray) -> Boolean = { gpx ->
        val load = withContext(dispatchers.io) { loader.load(RouteSource.Fetched(gpx)) }
        _state.takeRouteUnderTrip(load)?.let { followRoute(it) }
        load is RouteLoad.Loaded
    }

    private val avoidedRoads = KeptAvoided(application, _state)

    /** The way to a place along the roads, through the driver's stops. */
    val roadTrips =
        RoadTrips(
            _state,
            scope,
            roadService,
            here = { herePoint(application) },
            open = ::open,
            replace = swapRoute,
            drop = { id -> deleteRoute(id) },
            kept = avoidedRoads,
            compute = dispatchers.compute,
        )

    /** The route the driver draws by tapping the map. */
    val drawing =
        RouteDrawing(
            scope,
            dispatchers.main,
            roadLegs(
                roadService,
                options = { state.value.preferences.routeOptions },
                kept = { state.value.keptAvoided.map { it.point } },
                streets = { state.value.keptStreets },
                compute = dispatchers.compute,
            ),
            open = { gpx, onKept -> open(RouteSource.Fetched(gpx), onKept) },
            startArea = { maps.visible },
        )

    /** The path back to the route, asked for only when the driver taps. */
    val wayBack =
        WayBack(
            scope,
            dispatchers.main,
            nativeWayBackCore(
                { core },
                dispatchers.core,
                clock,
                choices = {
                    val now = state.value
                    WayBackChoices(now.preferences.routeOptions, now.keptAvoided.map { it.point }, now.keptStreets)
                },
                handOn = { update -> onCore { update } },
            ),
            roadService::route,
        )

    /** Fuel, charging, parking and food beside the route, asked only when the driver asks. */
    val nearby =
        Nearby(
            _state,
            scope,
            dispatchers.io,
            outside =
                NearbyOutside(
                    ask = { query -> roadService.beside(query).bytes },
                    remaining = { drive.value?.remainingM },
                ),
            core = nearbyCore({ core }, dispatchers.core),
            folder = File(application.filesDir, "nearby"),
            wallClock = wallClock,
        )

    /** The check of an imported or drawn route against the map, only when the driver asks. */
    internal val routeCheck =
        RouteChecker(
            _state,
            scope,
            dispatchers.main,
            NativeCheckCore(dispatchers.compute),
            CheckServices(
                online = application::isOnline,
                file = { id -> shelf.bytes(id) },
                match = roadService::match,
                way = roadService::route,
            ),
            open = { gpx -> open(RouteSource.Fetched(gpx)) },
        )

    /** The maps kept along whole routes. */
    private val routeKeeper =
        RouteKeeper(state, maps, scope, dispatchers.main, dispatchers.compute, online = application::isOnline)

    /**
     * Keeps the map of a saved route, at the driver's tap. The route is opened for it, which
     * also has the cameras and traffic lights beside it fetched and kept.
     */
    val keepOffline: (String) -> Unit = { id ->
        if (state.value.route?.id != id) {
            open(RouteSource.Saved(id))
        } else if (state.value.roadMarks == null) {
            roadside.refresh()
        }
        scope.launch(dispatchers.main) {
            state
                .first { it.phase != Phase.Loading }
                .route
                ?.takeIf { it.id == id }
                ?.let(routeKeeper::keep)
        }
    }

    /** Deletes the map kept for a route. The route stays, and its map can be kept again. */
    val dropOffline: (String) -> Unit = { id -> routeKeeper.forget(id) }

    /** Removes a route from the library, its map with it. */
    val deleteRoute: (String) -> Unit = { id ->
        shelf.delete(id)
        routeKeeper.forget(id)
    }

    /** Wakes the core when it asked to be woken and nothing else happened by then. */
    private val wake =
        WakeTimer(scope, dispatchers.core, clock) {
            val now = clock()
            onCore { tick(now) }
        }

    /** Reads route files. Also used to bring routes back from a backup. */
    val loader = RouteLoader(application.contentResolver, scope, dispatchers, shelf) { core }

    val backups =
        Backups(application.contentResolver, application.cacheDir, scope, dispatchers, _state, shelf, loader, ::restore) {
            places.restore(it)
        }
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
    val voiceChoices: suspend () -> List<VoiceOption> = { voiceCatalog.list(coreLanguage(voice.spoken).spokenTag()) }
    private val voiceCatalog = VoiceCatalog(application)

    /** Says a line in the voice picked, so the driver hears it. */
    val sampleVoice: (String) -> Unit = { text -> speaker.sample(text, coreLanguage(voice.spoken).spokenTag()) }

    /** The recorded voices, and the one in use in place of the speech engine. */
    val voicePacks =
        VoicePacks(
            VoicePackStore(File(application.filesDir, "voices"), ::knownClipIds),
            preferenceStore,
            scope,
            dispatchers.io,
            VoiceOut(
                clipLanguage = { tag -> clock().let { now -> onCore { setVoicePackLanguage(tag?.let(::coreLanguage), now) } } },
                play = { text, files -> speaker.sample(text, coreLanguage(voice.spoken).spokenTag(), Recorded(files)) },
            ),
        )

    /** Records the driver's own voice, in the language spoken now. */
    val voiceStudio =
        VoiceStudio(Recorder(application), File(application.filesDir, "voice-drafts"), voicePacks, scope, dispatchers.io) {
            val language = coreLanguage(voice.spoken)
            StudioPlan(language.spokenTag(), voiceClips(language, state.value.preferences.coreUnits()))
        }

    private val voiceFetch = VoiceFetch(application, scope, dispatchers.main) { on -> _state.update { it.copy(voiceDownloading = on) } }

    init {
        maps.kept.load()
        places.load()
        avoidedRoads.load()
        parked.load()
        val tag = voice.spoken
        // Before the first trip, so the first prompt finds its voice.
        voiceFetch.fetch(coreLanguage(tag).spokenTag())
        scope.launch(dispatchers.core) {
            core = createCore(tag) { _state.update { it.copy(problem = Problem.Other) } }
            coreReady = core != null
            // No trip runs yet, so these answer with nothing to do.
            val chosen = _state.value.preferences
            core?.setUnits(chosen.coreUnits(), clock())
            core?.setTalk(chosen.coreTalk(), clock())
            core?.setSpeedLimit(chosen.speedAlertKph?.toUShort(), clock())
            core?.setSpeedTolerance(chosen.speedMarginKph.toUByte(), clock())
            core?.setBreakReminder(chosen.breakAfterMin?.toUShort(), clock())
            core?.setRoadAlerts(chosen, clock())
        }
        val marker = preferenceStore.tripMarker?.takeIf { it.freshAt(wallClock()) }
        if (marker == null) preferenceStore.tripMarker = null else _state.update { it.copy(resumable = marker) }
        speaker.onPhoneSpeaker = initialPreferences.output == VoiceOutput.PhoneSpeaker
        speaker.volume = initialPreferences.volume.gain
        speaker.voiceName = initialPreferences.voiceName
        voicePacks.use(initialPreferences.voicePackId)
        voicePacks.load()
        shelf.load()
        history.load()
        // Warns where the plate may not drive on the open route. It watches the state by itself.
        val plateSources =
            PlateSources(fetch = { roadService.file(BuildConfig.RESTRICTIONS_URL).bytes }, core = { core }, wallClock = wallClock)
        watchPlate(application, _state, scope, dispatchers, plateSources)
    }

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
                withContext(dispatchers.main) {
                    roadside.refresh()
                    roadLimits.refresh()
                }
            }
        }
        return true
    }

    /** Back to the list of routes. Only a route that is not being driven can be put away. */
    fun closeRoute() {
        _state.update { it.withoutRoute() }
        // With no route both stop what they were asking for it.
        roadside.refresh()
        roadLimits.refresh()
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
        val route = _state.value.route
        val toPlace = route?.toPlace
        // A place with no road known to it has no line a demo could drive.
        val demoLine = route?.line?.takeIf { demoNext && toPlace == null }
        demoNext = false
        val listening =
            if (demoLine != null) {
                demo.start(demoLine) { fix ->
                    val now = clock()
                    onCore { location(fix, now) }
                }
            } else {
                location.start { fix ->
                    // Read the clock and convert on this thread: the core thread may run this much later.
                    val coreFix = fix.toCoreFix()
                    val now = clock()
                    onCore { location(coreFix, now) }
                    if (free) roadside.follow()
                }
            }
        if (!listening) {
            // Both were checked before this, but either can change while the service starts.
            _state.update { it.copy(problem = whyNotListening(location.hasPermission(), location.isEnabled())) }
            return
        }
        // A demo and a drive with no route are no trips to take up again, and leave the one offered as it is.
        val ownTrip = !free && demoLine == null
        synchronized(tripLock) {
            tripNumber.incrementAndGet()
            _state.update {
                it
                    .copy(
                        phase = Phase.Driving,
                        problem = null,
                        note = null,
                        signalLost = false,
                        paused = false,
                        demo = demoLine != null,
                        freeDrive = free,
                        driven = DrivenWay.None,
                        totals = null,
                        resumable = it.resumable.takeUnless { ownTrip },
                    )
            }
            _drive.value = null
        }
        // Kept until the trip ends, so a trip the system closed the app under can be taken up again.
        if (ownTrip) preferenceStore.tripMarker = route?.let { tripMarkerOf(it, wallClock()) }
        route?.let(places::wentTo)
        val now = clock()
        onCore { startOfTrip(free, toPlace, takenUpNext, now) }
        roadLimits.retry()
    }

    fun stop() {
        // Outside a trip only the prompt is stopped: the arrival screen stays, and so does a route
        // opened while the last prompt of the previous trip is still playing.
        // The name of a trip cut short, for the history. One that arrived is already in it.
        var cut: String? = null
        var goingTo: Point? = null
        var driving = false
        var demoed = false
        var lastSeen: Point? = null
        var free = false
        val trip = tripNumber.get()
        synchronized(tripLock) {
            val onTrip = _state.value.phase == Phase.Driving
            // A demo is not a trip driven, so it stays out of the history.
            demoed = onTrip && _state.value.demo
            driving = onTrip && !demoed
            if (onTrip) {
                cut = _state.value.route?.name
                goingTo = _state.value.route?.toPlace
                lastSeen = _drive.value?.position
                free = _state.value.freeDrive
                _state.update { it.stopped() }
                _drive.value = null
            }
        }
        location.stop()
        demo.stop()
        wake.arm(null)
        if (!demoed && !free) forgetTrip()
        // Ends the reading of what was around, and takes its marks off the map.
        if (free) roadside.refresh()
        val now = clock()
        onCore(within = lasting) {
            stopTrip(now).also { update ->
                // The core sums the trip up when it ends, so the totals are read after the stop,
                // and only when this stop ended it: one that arrived is in the history already.
                val totals = tripTotals()?.takeIf { driving }
                if (totals != null && CoreEvent.TRIP_STOPPED in update.events) {
                    history.record(totals, cut)
                    parked.stopped(demo = false, goingTo, totals.distanceM)
                    _state.update { it.offeringDriven(free && totals.wayDriven) }
                } else if (totals?.arrived == true && arrivalKept != trip) {
                    // The trip arrived in the core as the driver stopped it here, and its
                    // arrival was dropped as news of a trip that was over: it is kept now.
                    arrivalKept = trip
                    history.record(totals, cut)
                    parked.arrived(demo = false, totals.arrivedAt, lastSeen)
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

    /** Says the next maneuver again or, with [following], the one after it. */
    fun repeatPrompt(following: Boolean) {
        val now = clock()
        onCore { if (following) sayWhatFollows(now) else repeatPrompt(now) }
    }

    /** Drops the trip that was offered again, or the record of the one that just ended. */
    fun forgetTrip() {
        preferenceStore.tripMarker = null
        _state.update { if (it.resumable == null) it else it.copy(resumable = null) }
    }

    /** Keeps the way just driven to a place as a route of the library, under the name of the place. */
    @Suppress("TooGenericExceptionCaught") // Native code may throw anything. See [onCore].
    fun keepDriven() {
        val before = _state.getAndUpdate { it.keepingDriven() }
        if (before.driven != DrivenWay.Offered) return
        // The answer belongs to this trip. One that comes after the next trip began says
        // nothing about that one, whose own way may be waiting to be kept by then.
        val trip = tripNumber.get()
        scope.launch(dispatchers.core) {
            val kept =
                try {
                    core?.drivenRouteGpx()?.let { loader.restore(it, before.route?.name) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    // As for any call into the core: it ends in a line on screen, never in a crash.
                    Log.w(TAG, "The way driven could not be read (${e.javaClass.simpleName})")
                    false
                }
            synchronized(tripLock) { if (trip == tripNumber.get()) _state.update { it.keptDriven(kept) } }
        }
    }

    /** Applies a profile read from a backup, language included. */
    fun restore(values: Map<String, String>) {
        // A backup from before a choice existed leaves that choice as the driver has it now.
        val preferences = preferencesOf(values, kept = _state.value.preferences)
        choose { preferences }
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
        if (after.speedMarginKph != before.speedMarginKph) {
            clock().let { now -> onCore { setSpeedTolerance(after.speedMarginKph.toUByte(), now) } }
        }
        if (after.roadAlertSwitches() != before.roadAlertSwitches()) clock().let { now -> onCore { setRoadAlerts(after, now) } }
        if (after.roadMarks != before.roadMarks) roadside.refresh()
        if (after.wantsRoadData() != before.wantsRoadData()) roadLimits.refresh()
        if (after.coreUnits() != before.coreUnits()) clock().let { now -> onCore { setUnits(after.coreUnits(), now) } }
        if (after.coreTalk() != before.coreTalk()) clock().let { now -> onCore { setTalk(after.coreTalk(), now) } }
        if (after.speedAlertKph != before.speedAlertKph || after.breakAfterMin != before.breakAfterMin) {
            clock().let { now ->
                onCore {
                    setBreakReminder(after.breakAfterMin?.toUShort(), now)
                    setSpeedLimit(after.speedAlertKph?.toUShort(), now)
                }
            }
        }
    }

    /**
     * Makes the core speak the language the screen shows. Called when the activity is created,
     * which is also what happens when the device language changes while the app is open.
     */
    fun syncLanguage() {
        val tag = _state.value.languageTag()
        places.publish()
        // The region can change with the language, and the units follow it unless one was chosen.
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
            update?.let { perform(it, trip) }
            completedSpeech?.let(speech::finished)
        }
    }

    private suspend fun perform(
        update: Update,
        trip: Int,
    ) {
        for (effect in update.effects) {
            when (effect) {
                is CoreEffect.Speak -> {
                    speech.started(effect.id)
                    speaker.speak(effect.id, effect.text, effect.languageTag, voicePacks.recordedFor(effect.clips))
                }

                is CoreEffect.StopSpeaking -> {
                    speaker.stop()
                    speech.finished(effect.id)
                }
            }
        }
        // An update that was queued before the driver stopped belongs to a trip that is over,
        // also when the next trip has started since: its arrival must not end that one.
        // What the trip is, read once: by the time the main thread answers below, the next one may have started.
        val driven = _state.value
        if (driven.phase != Phase.Driving || trip != tripNumber.get()) return
        wake.arm(update.wakeAtMs)
        alerts.play(update.events, _state.value.preferences)
        val arrived = CoreEvent.ARRIVED in update.events
        // Read and recorded before this coroutine waits for anything: the core sums up the trip
        // that just arrived only until the next one starts.
        val totals = if (arrived) core?.tripTotals() else null
        totals?.takeUnless { driven.demo }?.let { history.record(it, driven.route?.name) }
        if (arrived) {
            arrivalKept = trip
            parked.arrived(driven.demo, totals?.arrivedAt, _drive.value?.position)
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

/** Why updates of the position could not be asked for. */
private fun whyNotListening(
    permitted: Boolean,
    enabled: Boolean,
): Problem =
    when {
        !permitted -> Problem.NoLocation
        !enabled -> Problem.LocationOff
        else -> Problem.NoGps
    }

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

private fun Preferences.coreUnits(): Units = if (unitsIn(deviceCountry()) == UnitSystem.Imperial) Units.IMPERIAL else Units.METRIC

private fun Preferences.coreTalk(): Talk =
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
