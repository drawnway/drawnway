package app.drawnway

import android.app.Application
import android.content.res.Resources
import android.location.Location
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.drawnway.core.Core
import app.drawnway.core.CoreEffect
import app.drawnway.core.CoreEvent
import app.drawnway.core.CoreException
import app.drawnway.core.DriveState
import app.drawnway.core.Language
import app.drawnway.core.LocationFix
import app.drawnway.core.Point
import app.drawnway.core.Update
import app.drawnway.nav.LocationSource
import app.drawnway.nav.Speaker
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Phase { Idle, Loading, Ready, Driving, Arrived }

enum class Problem { BadFile, NoLocation, Other }

data class LoadedRoute(
    val name: String?,
    val lengthMeters: Double,
    val turns: Int,
    val line: List<Point>,
)

data class UiState(
    val phase: Phase = Phase.Idle,
    val route: LoadedRoute? = null,
    val drive: DriveState? = null,
    val problem: Problem? = null,
    val voiceMissing: Boolean = false,
    val preferences: Preferences = Preferences(),
)

/**
 * Carries inputs to the core and does what the core asks. No navigation decision is made
 * here: this class only moves data between the platform and the core.
 */
class DriveViewModel(application: Application) : AndroidViewModel(application) {
    // One thread owns the core, so inputs reach it in the order they happened.
    private val coreThread = Executors.newSingleThreadExecutor { Thread(it, "dw-core") }
    private val coreDispatcher = coreThread.asCoroutineDispatcher()

    private val preferenceStore = PreferenceStore(application)
    private val _state = MutableStateFlow(UiState(preferences = preferenceStore.read()))
    val state: StateFlow<UiState> = _state.asStateFlow()

    /** The language the core was last told to speak. Main thread only. */
    private var spokenTag = Locale.getDefault().toLanguageTag()

    private val location = LocationSource(application)
    private val speaker = Speaker(
        application,
        onFinished = { id, succeeded -> onCore { speechFinished(id, succeeded, now()) } },
        onVoiceMissing = { _state.update { it.copy(voiceMissing = true) } },
    )
    private var core: Core? = null

    init {
        viewModelScope.launch(coreDispatcher) {
            core = try {
                Core(spokenTag)
            } catch (_: CoreException) {
                _state.update { it.copy(problem = Problem.Other) }
                null
            }
        }
    }

    fun hasLocationPermission(): Boolean = location.hasPermission()

    fun openRoute(uri: Uri) {
        _state.update { it.copy(phase = Phase.Loading, problem = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val loaded = try {
                val bytes = readCapped(uri)
                // The bindings pass the file to Rust without copying it, which needs a
                // direct buffer.
                val buffer = ByteBuffer.allocateDirect(bytes.size).put(bytes)
                buffer.flip()
                withContext(coreDispatcher) { core?.loadGpx(buffer) }
            } catch (_: CoreException) {
                null
            } catch (_: java.io.IOException) {
                null
            } catch (_: SecurityException) {
                null
            }
            _state.update { current ->
                if (loaded == null) {
                    current.copy(
                        phase = if (current.route == null) Phase.Idle else Phase.Ready,
                        problem = Problem.BadFile,
                    )
                } else {
                    current.copy(
                        phase = Phase.Ready,
                        route = LoadedRoute(
                            name = loaded.name,
                            lengthMeters = loaded.lengthM,
                            // The first and last maneuvers are the departure and the arrival.
                            turns = (loaded.maneuverCount.toInt() - 2).coerceAtLeast(0),
                            line = loaded.geometry,
                        ),
                        drive = null,
                        problem = null,
                    )
                }
            }
        }
    }

    fun start() {
        // A second tap, or the permission answer after a tap, must not start a second trip.
        if (_state.value.phase == Phase.Driving) return
        val listening = location.start { fix -> onCore { location(fix.toCoreFix(), now()) } }
        if (!listening) {
            _state.update { it.copy(problem = Problem.NoLocation) }
            return
        }
        _state.update { it.copy(phase = Phase.Driving, drive = null, problem = null) }
        onCore { startTrip(now()) }
    }

    fun stop() {
        location.stop()
        _state.update { it.copy(phase = Phase.Ready, drive = null) }
        onCore { stopTrip(now()) }
    }

    fun chooseShape(shape: VehicleShape) = save { it.copy(shape = shape) }

    fun chooseColor(color: VehicleColor) = save { it.copy(color = color) }

    /**
     * Stores the language and tells the core, which speaks the next prompt in it. The screen
     * text changes when the activity is recreated with the new language.
     */
    fun chooseLanguage(language: AppLanguage?) {
        save { it.copy(language = language) }
        syncLanguage()
    }

    /**
     * Makes the core speak the language the screen shows. Called when the activity is created,
     * which is also what happens when the device language changes while the app is open.
     */
    fun syncLanguage() {
        val tag = _state.value.preferences.language?.tag
            ?: Resources.getSystem().configuration.locales[0].toLanguageTag()
        if (tag == spokenTag) return
        spokenTag = tag
        _state.update { it.copy(voiceMissing = false) }
        onCore { setLanguage(coreLanguage(tag), now()) }
    }

    private fun save(change: (Preferences) -> Preferences) {
        val updated = change(_state.value.preferences)
        preferenceStore.write(updated)
        _state.update { it.copy(preferences = updated) }
    }

    private fun onCore(call: Core.() -> Update?) {
        viewModelScope.launch(coreDispatcher) {
            val update = try {
                core?.call()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A failure in the core must not take the app down in the middle of a drive.
                _state.update { it.copy(problem = Problem.Other) }
                null
            }
            update?.let { apply(it) }
        }
    }

    private suspend fun apply(update: Update) {
        for (effect in update.effects) {
            when (effect) {
                is CoreEffect.Speak -> speaker.speak(effect.id, effect.text, effect.languageTag)
                is CoreEffect.StopSpeaking -> speaker.stop()
            }
        }
        // An update that was queued before the driver stopped belongs to a trip that is over.
        if (_state.value.phase != Phase.Driving) return
        val arrived = CoreEvent.ARRIVED in update.events
        if (arrived) withContext(Dispatchers.Main) { location.stop() }
        _state.update { current ->
            when {
                current.phase != Phase.Driving -> current
                arrived -> current.copy(phase = Phase.Arrived, drive = null)
                else -> current.copy(drive = update.drive)
            }
        }
    }

    private fun readCapped(uri: Uri): ByteArray {
        val resolver = getApplication<Application>().contentResolver
        val stream = resolver.openInputStream(uri) ?: throw java.io.IOException("no stream")
        return stream.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(chunk)
                if (read < 0) break
                out.write(chunk, 0, read)
                if (out.size() > MAX_ROUTE_BYTES) throw java.io.IOException("file too large")
            }
            out.toByteArray()
        }
    }

    override fun onCleared() {
        location.stop()
        speaker.close()
        coreThread.execute {
            core?.close()
            core = null
        }
        coreThread.shutdown()
    }

    private companion object {
        /** The core refuses larger files too; this avoids reading them into memory first. */
        const val MAX_ROUTE_BYTES = 32 * 1024 * 1024

        fun now(): ULong = SystemClock.elapsedRealtime().toULong()

        /** The core picks the closest language it speaks; English when there is none. */
        fun coreLanguage(tag: String): Language = when (Locale.forLanguageTag(tag).language) {
            "pt" -> Language.PORTUGUESE_BRAZIL
            "es" -> Language.SPANISH
            "zh" -> Language.CHINESE_SIMPLIFIED
            else -> Language.ENGLISH
        }

        fun Location.toCoreFix() = LocationFix(
            lat = latitude,
            lng = longitude,
            accuracyM = if (hasAccuracy()) accuracy.toDouble() else 50.0,
            speedMps = if (hasSpeed()) speed.toDouble() else null,
            bearingDeg = if (hasBearing()) bearing.toDouble() else null,
            timeMs = (elapsedRealtimeNanos / 1_000_000).toULong(),
        )
    }
}
