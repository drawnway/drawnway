package app.drawnway

import android.content.Context
import android.util.Log
import app.drawnway.core.Core
import app.drawnway.core.RestrictionException
import app.drawnway.core.Restrictions
import app.drawnway.core.restrictionRulesExpireAt
import app.drawnway.core.restrictionRulesNames
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val TAG = "PlateCore"

/** What the plate warning takes from the session. */
internal class PlateSources(
    /** The published rules file. Null when it could not be had. */
    val fetch: suspend () -> ByteArray?,
    /** Read on the core thread only. Null when the core did not start. */
    val core: () -> Core?,
    val wallClock: () -> Long,
)

/** Starts the plate warning for as long as [scope] lives. */
internal fun watchPlate(
    context: Context,
    state: MutableStateFlow<UiState>,
    scope: CoroutineScope,
    dispatchers: DriveDispatchers,
    sources: PlateSources,
): Job {
    val rules =
        PlateRules(
            folder = File(context.filesDir, "restrictions"),
            scope = scope,
            io = dispatchers.io,
            fetch = sources.fetch,
            ageOf = { bytes -> withContext(dispatchers.core) { sources.core()?.let { ageOfRules(bytes) } } },
            wallClock = sources.wallClock,
        )
    val warnings =
        PlateWarnings(
            state,
            rules = rules::current,
            check = { bytes, plate, vehicle, at ->
                withContext(dispatchers.core) { restrictionsOf(sources.core(), bytes, plate, vehicle, at) }
            },
            wallClock = sources.wallClock,
            names = { bytes -> withContext(dispatchers.compute) { namesOfRules(bytes) } },
        )
    return scope.launch { warnings.watch() }
}

private fun namesOfRules(bytes: ByteArray): List<String> =
    try {
        restrictionRulesNames(bytes.direct())
    } catch (e: RestrictionException) {
        Log.w(TAG, "The rules have no names to show (${e.javaClass.simpleName})")
        emptyList()
    }

// As for any call into the core: whatever the native code throws must never end a drive. Only the
// class is logged, since a message could quote what was passed in.
@Suppress("TooGenericExceptionCaught")
private fun ageOfRules(bytes: ByteArray): RulesAge? =
    try {
        RulesAge(restrictionRulesExpireAt(bytes.direct()))
    } catch (e: Exception) {
        Log.w(TAG, "The restriction rules cannot be read (${e.javaClass.simpleName})")
        null
    }

@Suppress("TooGenericExceptionCaught")
private fun restrictionsOf(
    core: Core?,
    bytes: ByteArray,
    plate: String,
    vehicle: PlateVehicle,
    atUnixMs: Long,
): Restrictions? =
    try {
        core?.restrictions(bytes.direct(), plate, vehicle.kind, vehicle.size, atUnixMs)
    } catch (e: Exception) {
        Log.w(TAG, "The route was not checked against the rules (${e.javaClass.simpleName})")
        null
    }
