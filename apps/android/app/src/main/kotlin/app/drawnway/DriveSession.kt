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
import app.drawnway.core.Talk
import app.drawnway.core.Units
import app.drawnway.core.Update
import app.drawnway.nav.LocationSource
import app.drawnway.nav.Speaker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
import kotlin.coroutines.EmptyCoroutineContext

private const val TAG = "DriveSession"

/** Matches the path in `res/xml/shared_files.xml`. */
private const val SHARED_FOLDER = "shared"

/** The core refuses larger files too; this avoids reading them into memory first. */
private const val MAX_ROUTE_BYTES = 16 * 1024 * 1024
private const val READ_CHUNK_BYTES = 64 * 1024

/** How long another app may take to hand over a file. */
private const val PROVIDER_LIMIT_MS = 30_000L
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
    private val _state = MutableStateFlow(UiState(preferences = initialPreferences))
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val _drive = MutableStateFlow<DriveState?>(null)

    /** The position, the next turn and the distance left. Null outside a trip and before the first fix. */
    val drive: StateFlow<DriveState?> = _drive.asStateFlow()

    /** Keeps the phase and the position in step when the screen reads both. */
    private val tripLock = Any()

    /** The language the core was last told to speak. Written on the main thread, read by the speech engine's. */
    @Volatile
    private var spokenTag = Locale.getDefault().toLanguageTag()

    private val location = LocationSource(application)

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
    private val speaker =
        Speaker(
            application,
            onFinished = { id, succeeded ->
                val now = clock()
                onCore(completedSpeech = id) { speechFinished(id, succeeded, now) }
            },
            onVoiceMissing = { _state.update { it.copy(voiceMissing = true) } },
            // A prompt in the language chosen now proves it has a voice. One that was still
            // playing in the language before it proves nothing.
            onVoiceHeard = { tag -> if (tag == spokenTag) _state.update { if (it.voiceMissing) it.copy(voiceMissing = false) else it } },
        )

    /** Touched on the core thread only, which is why it needs no lock. */
    private var core: Core? = null

    /** Set once the core exists, so a trip is never started without one. */
    @Volatile
    private var coreReady = false

    init {
        val tag = spokenTag
        scope.launch(dispatchers.core) {
            core = createCore(tag)
            coreReady = core != null
            // No trip runs yet, so these answer with nothing to do.
            val chosen = _state.value.preferences
            core?.setUnits(chosen.coreUnits(), clock())
            core?.setTalk(chosen.coreTalk(), clock())
        }
        speaker.onPhoneSpeaker = initialPreferences.output == VoiceOutput.PhoneSpeaker
        shelf.load()
    }

    fun isLocationEnabled(): Boolean = location.isEnabled()

    fun hasLocationPermission(): Boolean = location.hasPermission()

    suspend fun awaitArrivalSpeech() {
        if (state.value.phase == Phase.Arrived) speech.awaitIdle()
    }

    /** Opens a picked file or a route of the library. A picked file that holds a route is kept. */
    fun open(source: RouteSource) {
        // One load at a time, and none over a trip: two quick taps must not race to be the route.
        val before = _state.getAndUpdate { it.loading() ?: it }
        if (before.loading() == null) return
        scope.launch(dispatchers.io) {
            val load = loadRoute(source)
            _state.update { it.afterRouteLoad(load) }
        }
    }

    /** Back to the list of routes. Only a route that is not being driven can be put away. */
    fun closeRoute() {
        _state.update { it.withoutRoute() }
    }

    fun startFailed(problem: Problem) {
        _state.update { it.copy(problem = problem) }
    }

    fun start() {
        if (_state.value.phase != Phase.Ready) return
        if (!coreReady) {
            _state.update { it.copy(problem = Problem.Other) }
            return
        }
        val listening =
            location.start { fix ->
                // Read the clock and convert on this thread: the core thread may run this much later.
                val coreFix = fix.toCoreFix()
                val now = clock()
                onCore { location(coreFix, now) }
            }
        if (!listening) {
            // Both were checked before this, but either can change while the service starts.
            val problem =
                when {
                    !location.hasPermission() -> Problem.NoLocation
                    !location.isEnabled() -> Problem.LocationOff
                    else -> Problem.NoGps
                }
            _state.update { it.copy(problem = problem) }
            return
        }
        synchronized(tripLock) {
            _state.update { it.copy(phase = Phase.Driving, problem = null) }
            _drive.value = null
        }
        val now = clock()
        onCore { startTrip(now) }
    }

    fun stop() {
        // Outside a trip only the prompt is stopped: the arrival screen stays, and so does a route
        // opened while the last prompt of the previous trip is still playing.
        synchronized(tripLock) {
            if (_state.value.phase == Phase.Driving) {
                _state.update { it.copy(phase = Phase.Ready) }
                _drive.value = null
            }
        }
        location.stop()
        val now = clock()
        onCore { stopTrip(now) }
    }

    /**
     * Stores the language and tells the core, which speaks the next prompt in it. The screen
     * text changes when the activity is recreated with the new language.
     */
    fun chooseLanguage(language: AppLanguage?) {
        save { it.copy(language = language) }
        syncLanguage()
    }

    /** Applies a change to what the menu holds. The voice follows it at once, mid trip too. */
    fun choose(change: (Preferences) -> Preferences) {
        val before = _state.value.preferences
        save(change)
        val after = _state.value.preferences
        speaker.onPhoneSpeaker = after.output == VoiceOutput.PhoneSpeaker
        if (after.coreUnits() != before.coreUnits()) clock().let { now -> onCore { setUnits(after.coreUnits(), now) } }
        if (after.coreTalk() != before.coreTalk()) clock().let { now -> onCore { setTalk(after.coreTalk(), now) } }
    }

    /**
     * Makes the core speak the language the screen shows. Called when the activity is created,
     * which is also what happens when the device language changes while the app is open.
     */
    fun syncLanguage() {
        val tag =
            _state.value.preferences.language
                ?.tag
                ?: Resources
                    .getSystem()
                    .configuration.locales[0]
                    .toLanguageTag()
        // The region can change with the language, and the units follow it unless one was chosen.
        if (_state.value.preferences.units == null) {
            val units = _state.value.preferences.coreUnits()
            val at = clock()
            onCore { setUnits(units, at) }
        }
        if (tag == spokenTag) return
        spokenTag = tag
        _state.update { it.copy(voiceMissing = false) }
        val now = clock()
        onCore { setLanguage(coreLanguage(tag), now) }
    }

    private fun save(change: (Preferences) -> Preferences) {
        val updated = _state.updateAndGet { it.copy(preferences = change(it.preferences)) }.preferences
        preferenceStore.write(updated)
    }

    /** Runs on the core thread. Starting the core can fail when its native library is missing. */
    private fun createCore(tag: String): Core? =
        try {
            Core(tag)
        } catch (e: CoreException) {
            coreFailed(e)
        } catch (e: LinkageError) {
            coreFailed(e)
        }

    private fun coreFailed(cause: Throwable): Core? {
        Log.w(TAG, "The core did not start", cause)
        _state.update { it.copy(problem = Problem.Other) }
        return null
    }

    // The generic catch is on purpose: the core is native code, and whatever it throws must end in
    // an error line on screen, never in a crash in the middle of a drive.
    @Suppress("TooGenericExceptionCaught")
    private fun onCore(
        completedSpeech: ULong? = null,
        call: Core.() -> Update?,
    ) {
        scope.launch(dispatchers.core) {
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
            update?.let { perform(it) }
            completedSpeech?.let(speech::finished)
        }
    }

    private suspend fun perform(update: Update) {
        for (effect in update.effects) {
            when (effect) {
                is CoreEffect.Speak -> {
                    speech.started(effect.id)
                    speaker.speak(effect.id, effect.text, effect.languageTag)
                }

                is CoreEffect.StopSpeaking -> {
                    speaker.stop()
                    speech.finished(effect.id)
                }
            }
        }
        // An update that was queued before the driver stopped belongs to a trip that is over.
        if (_state.value.phase != Phase.Driving) return
        if (CoreEvent.ARRIVED in update.events) withContext(dispatchers.main) { location.stop() }
        synchronized(tripLock) {
            val next = _state.updateAndGet { it.afterUpdate(update) }
            _drive.value = if (next.phase == Phase.Driving) update.drive else null
        }
    }

    private suspend fun loadRoute(source: RouteSource): RouteLoad =
        try {
            val saved = (source as? RouteSource.Saved)?.let { shelf.open(it.id) ?: throw IOException("saved route is gone") }
            val reversed = (source as? RouteSource.Saved)?.reversed == true
            val bytes = saved?.second ?: readFromProvider((source as RouteSource.Picked).uri)
            // The bindings pass the file to Rust without copying it, which needs a direct buffer.
            val buffer =
                ByteBuffer.allocateDirect(bytes.size).apply {
                    put(bytes)
                    flip()
                }
            val route =
                withContext(dispatchers.core) {
                    core?.loadRoute(buffer, reversed)?.let { loaded ->
                        LoadedRoute(
                            name = loaded.name,
                            lengthMeters = loaded.lengthM,
                            turns = loaded.turns.toInt(),
                            line = loaded.geometry,
                            along = loaded.geometryAlongM,
                            reversed = reversed,
                        )
                    }
                }
            if (route == null) {
                RouteLoad.Unavailable
            } else {
                // The name the user gave it in the library wins over the one inside the file.
                val entry = saved?.first ?: shelf.keep(bytes, route)
                RouteLoad.Loaded(route.named(entry), kept = entry != null)
            }
        } catch (e: CoreException) {
            rejected(e)
        } catch (e: IOException) {
            rejected(e)
        } catch (e: SecurityException) {
            rejected(e)
        }

    /**
     * Reads a file another app serves. That app is not trusted: it may fail in any way, or
     * never answer, and neither may crash this app or leave the screen waiting forever.
     */
    private suspend fun readFromProvider(uri: Uri): ByteArray {
        val reading = scope.async(dispatchers.io) { application.contentResolver.readGuarded(uri) }
        // The wait ends on time even when the read itself is stuck inside the other app.
        val read = withTimeoutOrNull(PROVIDER_LIMIT_MS) { reading.await() }
        reading.cancel()
        return when (read) {
            is ProviderRead.Done -> read.bytes
            is ProviderRead.Failed -> throw read.error
            null -> throw IOException("the provider did not answer")
        }
    }

    override fun close() {
        location.stop()
        // Work already queued still runs first. The last block frees what the core feeds, then
        // closes the dispatcher, which stops its thread.
        dispatchers.core.dispatch(EmptyCoroutineContext) {
            core?.close()
            core = null
            speaker.close()
            (dispatchers.core as? AutoCloseable)?.close()
        }
    }
}

/** Where a route comes from when it is opened. */
internal sealed interface RouteSource {
    data class Picked(
        val uri: Uri,
    ) : RouteSource

    data class Saved(
        val id: String,
        /** Driven from the end of the file to its start. */
        val reversed: Boolean = false,
    ) : RouteSource
}

private class FileTooLargeException : IOException("file too large")

private sealed interface ProviderRead {
    class Done(
        val bytes: ByteArray,
    ) : ProviderRead

    class Failed(
        val error: Exception,
    ) : ProviderRead
}

/**
 * Only the class and the core's kind of problem are logged: the message of these can hold
 * the file name or its content.
 */
private fun rejected(cause: Exception): RouteLoad {
    val problem = (cause as? CoreException.BadRouteFile)?.problem
    Log.w(TAG, "A route file was rejected (${cause.javaClass.simpleName}, $problem)")
    return RouteLoad.BadFile(if (cause is FileTooLargeException) Problem.FileTooLarge else fileProblem(problem))
}

// Any exception of the other app's provider reaches this call, whatever its type.
@Suppress("TooGenericExceptionCaught")
private suspend fun ContentResolver.readGuarded(uri: Uri): ProviderRead =
    try {
        ProviderRead.Done(readCapped(uri))
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        ProviderRead.Failed(e)
    } catch (e: SecurityException) {
        ProviderRead.Failed(e)
    } catch (e: RuntimeException) {
        ProviderRead.Failed(IOException("the provider failed (${e.javaClass.simpleName})"))
    }

private suspend fun ContentResolver.readCapped(uri: Uri): ByteArray {
    val stream = openInputStream(uri) ?: throw IOException("no stream")
    return stream.use { input ->
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(READ_CHUNK_BYTES)
        while (true) {
            // Closing the session cancels the read at the next chunk.
            currentCoroutineContext().ensureActive()
            val read = input.read(chunk)
            if (read < 0) break
            out.write(chunk, 0, read)
            if (out.size() > MAX_ROUTE_BYTES) throw FileTooLargeException()
        }
        out.toByteArray()
    }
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
