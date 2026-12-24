package app.drawnway.nav

import android.content.Context
import android.util.Log
import app.drawnway.core.inBestOrder
import app.drawnway.core.stopTimesRequest
import app.drawnway.direct
import com.valhalla.valhalla.Valhalla
import com.valhalla.valhalla.ValhallaException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.coroutines.EmptyCoroutineContext

private const val TAG = "PhoneRouter"
private const val SETTINGS = "engine/valhalla.json"
private const val ROADS = "@ROADS@"

/** The engine holds about 100 MB while it is open, and opens again in a second. */
private const val CLOSED_AFTER_MS = 2 * 60_000L

/** Calculates routes from one file of roads. Each call may take seconds and cannot be stopped. */
internal interface RoadEngine : AutoCloseable {
    fun route(request: String): String

    fun match(request: String): String

    /** The driving time between every two places of a request. */
    fun times(request: String): String
}

/** Valhalla, the router the public servers run too, inside the app. */
private class ValhallaEngine(
    settings: File,
) : RoadEngine {
    private val engine = Valhalla(settings.path)

    override fun route(request: String): String = said { engine.routeRaw(request) }

    override fun match(request: String): String = said { engine.traceAttributesRaw(request) }

    override fun times(request: String): String = said { engine.matrixRaw(request) }

    override fun close() = engine.close()

    /** The library throws what the engine refused, with its words in the message. */
    private fun said(answer: () -> String): String =
        try {
            answer()
        } catch (e: ValhallaException.Internal) {
            e.message ?: throw IOException("the engine gave no answer", e)
        } catch (e: ValhallaException) {
            throw IOException("the engine answered what cannot be read", e)
        }
}

/** Opens the engine on a file of roads. */
internal fun Context.valhalla(roads: File): RoadEngine {
    val text = assets.open(SETTINGS).use { it.readBytes().decodeToString() }
    val settings = File(noBackupFilesDir, "valhalla.json")
    settings.writeText(text.replace(ROADS, roads.path))
    return ValhallaEngine(settings)
}

/**
 * Calculates routes on the device, for what lies inside a region kept there. It takes the
 * requests the core writes for the public server and gives the same answers.
 */
internal class PhoneRouter(
    /** The file of roads that can answer a request, or null when none can. */
    private val roadsFor: (String) -> File?,
    private val open: (File) -> RoadEngine,
    private val scope: CoroutineScope,
    io: CoroutineDispatcher,
    private val report: (Throwable) -> Unit = { Log.w(TAG, "The route was not calculated on the device", it) },
) {
    /** One at a time: the engine is not made for more, and two would take twice the memory. */
    private val lane = io.limitedParallelism(1)

    /** Touched in [lane] only. */
    private var engine: Pair<File, RoadEngine>? = null
    private var closing: Job? = null

    /** Null when no region kept on the device can answer. */
    suspend fun route(
        request: String,
        bestOrder: Boolean,
    ): RoadAnswer? =
        ask(request) { engine ->
            // An order that was asked for and not found is left to the server, not taken for the one typed.
            val ordered = if (bestOrder) inBestOrder(engine, request) ?: return@ask null else null
            val answer = answerOf(engine.route(ordered?.request ?: request))
            RoadAnswer(answer.bytes, answer.problem, ordered?.order?.map { it.toInt() })
        }

    suspend fun match(request: String): RoadAnswer? = ask(request) { answerOf(it.match(request)) }

    private fun inBestOrder(
        engine: RoadEngine,
        request: String,
    ) = stopTimesRequest(request)?.let { inBestOrder(request, engine.times(it).encodeToByteArray().direct()) }

    private suspend fun ask(
        request: String,
        question: (RoadEngine) -> RoadAnswer?,
    ): RoadAnswer? =
        withContext(lane) {
            val roads = roadsFor(request) ?: return@withContext null
            closing?.cancel()
            try {
                question(engineOn(roads))
            } catch (e: IOException) {
                failed(e)
            } catch (e: IllegalStateException) {
                failed(e)
            } catch (e: UnsatisfiedLinkError) {
                // A phone whose processor the engine was not built for.
                failed(e)
            } finally {
                closing =
                    scope.launch(lane) {
                        delay(CLOSED_AFTER_MS)
                        close()
                    }
            }
        }

    /** Lets the engine go, after the question it may be answering. For the end of [scope]. */
    fun release() = lane.dispatch(EmptyCoroutineContext) { close() }

    private fun failed(why: Throwable): RoadAnswer? {
        report(why)
        close()
        return null
    }

    private fun engineOn(roads: File): RoadEngine {
        engine?.let { (file, engine) -> if (file == roads) return engine }
        close()
        return open(roads).also { engine = roads to it }
    }

    private fun close() {
        engine?.second?.close()
        engine = null
    }
}

/** As the engine writes it, `{"code":442,...`, or as the library puts it in words, `...(code=442, ...`. */
private val REFUSED = Regex("""^(?:\s*\{\s*"code"\s*:|\w+\(code=)\s*(-?\d+)""")

/** The engine says what went wrong in the text it gives in place of a route. */
internal fun answerOf(text: String): RoadAnswer {
    val code = REFUSED.find(text)?.groupValues?.get(1) ?: return RoadAnswer(text.encodeToByteArray())
    return RoadAnswer(problem = problemOfCode(code))
}
