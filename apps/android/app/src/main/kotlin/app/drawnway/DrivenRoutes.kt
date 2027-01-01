package app.drawnway

import android.util.Log
import app.drawnway.core.Core
import app.drawnway.core.Point
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val TAG = "DrivenRoutes"

/** How often a drive under way is kept, in case the system closes the app before it ends. */
private const val KEEP_EVERY_MS = 60_000L

/** Less than this is no way to drive again. The core says the same of a whole one. */
private const val SHORTEST_M = 100.0

/** What the core has of a drive. */
internal class DrivenCore(
    /** The whole of the last one, as a route file. Null when a stretch was not seen. */
    val whole: () -> ByteArray?,
    /** The stretches seen, when it is not whole. */
    val parts: () -> List<List<Point>>,
    /** The stretches of the one under way. */
    val soFar: () -> List<List<Point>>,
) {
    constructor(core: () -> Core?) : this(
        { core()?.drivenRouteGpx() },
        { core()?.drivenParts().orEmpty() },
        { core()?.drivenSoFar().orEmpty() },
    )
}

/** Where the work of [DrivenRoutes] runs. */
internal class DrivenScopes(
    /** Ends with the app. */
    val app: CoroutineScope,
    /** Goes on when the app is closed, which is often what ends a drive. */
    val lasting: CoroutineScope,
    val core: CoroutineDispatcher,
    val main: CoroutineDispatcher,
)

/** Makes routes of the way just driven: at a tap, or by itself for a drive that was recorded. */
internal class DrivenRoutes(
    private val state: MutableStateFlow<UiState>,
    private val scopes: DrivenScopes,
    private val core: DrivenCore,
    /** Keeps a route file and gives its id. Null when it was not kept. */
    private val keep: suspend (file: ByteArray, name: String?) -> String?,
    private val open: (id: String) -> Unit,
    /** Opens the stretches that were seen on the drawing screen, for the roads between them to be found. */
    private val complete: (Drawing) -> Unit,
    private val drafts: DrawingDrafts,
    /** The number of the trip under way, or of the last one. */
    private val trip: () -> Int,
) {
    private var keeping: Job? = null

    /** Keeps the way driven, which the driver asked for. */
    fun keep() {
        if (state.getAndUpdate { it.keepingDriven() }.driven != DrivenWay.Offered) return
        val asked = trip()
        val name = state.value.route?.title
        scopes.lasting.launch(scopes.core) {
            val file = quietly { core.whole() }
            answer(asked, file?.let { keep(it, name) })
        }
    }

    /** A drive recorded as [name] begins: what was driven of it is kept as a drawing until it ends. */
    fun recording(name: String) {
        keeping?.cancel()
        val asked = trip()
        keeping =
            scopes.app.launch(scopes.core) {
                while (true) {
                    delay(KEEP_EVERY_MS)
                    if (asked != trip() || state.value.phase != Phase.Driving) break
                    val parts = quietly { core.soFar() }.orEmpty()
                    if (parts.isNotEmpty()) drafts.write(drawingOfDrive(name, parts), from = null)
                }
            }
    }

    /**
     * The drive recorded as [name] ended: its way becomes a route and is shown. Called on the
     * thread of the core, and reads it at once: closing the app closes the core right after.
     */
    fun recorded(name: String) {
        val asked = trip()
        val offered = state.getAndUpdate { it.keepingDriven() }.driven == DrivenWay.Offered
        val file = if (offered) quietly { core.whole() } else null
        val parts = if (file == null) stretches() else emptyList()
        val writing = keeping
        scopes.lasting.launch {
            writing?.cancelAndJoin()
            when {
                file != null -> {
                    val id = keep(file, name)
                    drafts.clear()
                    if (answer(asked, id)) showIfFree(asked) { open(checkNotNull(id)) }
                }

                parts.isNotEmpty() -> {
                    val drawing = drawingOfDrive(name, parts)
                    drafts.write(drawing, from = null)
                    showIfFree(asked) { complete(drawing) }
                }

                else -> {
                    drafts.clear()
                    if (asked == trip()) state.update { it.copy(problem = Problem.NothingRecorded) }
                }
            }
        }
    }

    /** The core gives up a way in very many pieces. What it still has of it is worth completing. */
    private fun stretches(): List<List<Point>> =
        quietly { core.parts() }.orEmpty().ifEmpty {
            quietly { core.soFar() }.orEmpty().takeIf { seen -> seen.sumOf(::lengthMeters) >= SHORTEST_M }.orEmpty()
        }

    /** Nothing takes the place of the next trip, nor of what was opened since. */
    private fun showIfFree(
        asked: Int,
        show: () -> Unit,
    ) {
        scopes.app.launch(scopes.main) {
            if (asked == trip() && state.value.phase == Phase.Idle) show()
        }
    }

    /**
     * The answer belongs to the trip [asked]. One that comes after the next trip began says
     * nothing about that one, whose own way may be waiting to be kept by then.
     */
    private fun answer(
        asked: Int,
        kept: String?,
    ): Boolean {
        if (asked != trip()) return false
        state.update { it.keptDriven(kept != null) }
        return kept != null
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
        // The first stretch starts the drawing. A road leads to where each other one begins, unless it
        // goes on from the end of the one before.
        val last =
            drawing.trace.spots
                .lastOrNull()
                ?.at
        val there = if (last == null || last == part.first()) drawing else drawing.add(part.first())
        there.addByHand(part)
    }

/** A recorded drive as a drawing to be completed and saved. */
internal fun drawingOfDrive(
    name: String,
    parts: List<List<Point>>,
): Drawing = drawingOfParts(parts).copy(name = name, incomplete = parts.size > 1)
