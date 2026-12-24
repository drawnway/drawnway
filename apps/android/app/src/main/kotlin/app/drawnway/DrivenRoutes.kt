package app.drawnway

import android.util.Log
import app.drawnway.core.Core
import app.drawnway.core.Point
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "DrivenRoutes"

/** What the core has of the last drive. */
internal class DrivenCore(
    /** The whole of it, as a route file. Null when a stretch was not seen. */
    val whole: () -> ByteArray?,
    /** The stretches seen, when it is not whole. */
    val parts: () -> List<List<Point>>,
) {
    constructor(core: () -> Core?) : this({ core()?.drivenRouteGpx() }, { core()?.drivenParts().orEmpty() })
}

/** Makes routes of the way just driven: at a tap, or by itself for a drive that was recorded. */
internal class DrivenRoutes(
    private val state: MutableStateFlow<UiState>,
    private val scope: CoroutineScope,
    /** Where the core lives. */
    private val onCore: CoroutineDispatcher,
    private val main: CoroutineDispatcher,
    private val core: DrivenCore,
    private val keep: suspend (file: ByteArray, name: String?) -> Boolean,
    private val open: (id: String) -> Unit,
    /** Opens the stretches that were seen on the drawing screen, for the roads between them to be found. */
    private val complete: (name: String, parts: List<List<Point>>) -> Unit,
    /** The number of the trip under way, or of the last one. */
    private val trip: () -> Int,
) {
    /** Keeps the way driven, which the driver asked for. */
    fun keep() {
        if (state.getAndUpdate { it.keepingDriven() }.driven != DrivenWay.Offered) return
        val asked = trip()
        val name = state.value.route?.name
        scope.launch(onCore) { finish(asked, name) }
    }

    /** The drive recorded as [name] ended: its way becomes a route and is shown. */
    fun recorded(name: String) {
        val asked = trip()
        scope.launch(onCore) {
            if (state.getAndUpdate { it.keepingDriven() }.driven == DrivenWay.Offered) {
                if (finish(asked, name)) {
                    state.value.saved
                        .firstOrNull()
                        ?.takeIf { state.value.phase == Phase.Idle }
                        ?.let { withContext(main) { open(it.id) } }
                }
                return@launch
            }
            val parts = quietly { core.parts() }.orEmpty()
            when {
                // Another trip has begun, or something else was opened: nothing takes its place.
                asked != trip() || state.value.phase != Phase.Idle -> Unit

                parts.isEmpty() -> state.update { it.copy(problem = Problem.NothingRecorded) }

                else -> withContext(main) { complete(name, parts) }
            }
        }
    }

    /**
     * The answer belongs to the trip [asked]. One that comes after the next trip began says
     * nothing about that one, whose own way may be waiting to be kept by then.
     */
    private suspend fun finish(
        asked: Int,
        name: String?,
    ): Boolean {
        val file = quietly { core.whole() }
        val kept = file?.let { keep(it, name) }
        if (asked != trip()) return false
        state.update { it.keptDriven(kept) }
        return kept == true
    }

    // As for any call into the core: it ends in a line on screen, never in a crash.
    @Suppress("TooGenericExceptionCaught")
    private fun <T> quietly(call: () -> T?): T? =
        try {
            call()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Log.w(TAG, "The way driven could not be read (${e.javaClass.simpleName})")
            null
        }
}

/** The stretches driven as they were seen, and a road to be found from the end of each to the next. */
internal fun drawingOfParts(parts: List<List<Point>>): Drawing =
    parts.fold(Drawing()) { drawing, part ->
        // The first stretch starts the drawing. A road leads to where each other one begins.
        val there = if (drawing.trace.spots.isEmpty()) drawing else drawing.add(part.first())
        there.addByHand(part)
    }
