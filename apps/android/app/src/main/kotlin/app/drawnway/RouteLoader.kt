package app.drawnway

import android.content.ContentResolver
import android.net.Uri
import android.util.Log
import app.drawnway.core.Core
import app.drawnway.core.CoreException
import app.drawnway.core.RouteInfo
import app.drawnway.core.broughtInRoute
import app.drawnway.core.isRoadRouteFile
import app.drawnway.core.readPlannedRoute
import app.drawnway.core.routeInfo
import app.drawnway.core.routeTracks
import app.drawnway.voice.NoteSounds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer

private const val TAG = "RouteLoader"

/** The core refuses larger files too; this avoids reading them into memory first. */
internal const val MAX_ROUTE_BYTES = 16 * 1024 * 1024
private const val READ_CHUNK_BYTES = 64 * 1024

/** How long another app may take to hand over a file. */
internal const val PROVIDER_LIMIT_MS = 30_000L

/**
 * Turns a file into a route: reads it, has the core check it and keeps it in the library.
 * [core] is read on the core thread only.
 */
internal class RouteLoader(
    private val resolver: ContentResolver,
    private val scope: CoroutineScope,
    private val dispatchers: DriveDispatchers,
    private val shelf: RouteShelf,
    /** Takes what a route file has to be heard, before the route is shown. */
    private val keepSounds: (ByteArray) -> Unit,
    /** The saved routes a new search takes the place of, as they are when asked for. */
    private val earlier: suspend (LoadedRoute) -> () -> List<SavedRoute>,
    private val core: () -> Core?,
) {
    /** Files served by other apps are read here: one that never answers holds a place of these, not of the app's own file work. */
    private val providers = dispatchers.io.limitedParallelism(PROVIDER_READS)

    suspend fun load(source: RouteSource): RouteLoad =
        try {
            val read = read(source)
            val tracks = if (source is RouteSource.Picked) routeTracks(read.bytes.direct()) else emptyList()
            if (tracks.isNotEmpty()) return RouteLoad.WhichTrack(TrackQuestion(tracks, read.bytes))
            val saved = read.entry
            val route = parse(read.bytes, (source as? RouteSource.Saved)?.reversed == true, read.corrected)
            if (route == null) {
                RouteLoad.Unavailable
            } else if (source is RouteSource.Sample) {
                // Nothing is said of it not being kept: it was never meant to be.
                RouteLoad.Loaded(route.copy(sample = true), kept = true)
            } else {
                // The name the user gave it in the library wins over the one inside the file.
                val entry = saved ?: keep(read.bytes, route, source as? RouteSource.Fetched)
                if (saved != null && saved.shape.isEmpty()) shelf.sketch(saved.id, sketchOf(route.line))
                RouteLoad.Loaded(route.named(entry).copy(id = entry?.id), kept = entry != null)
            }
        } catch (e: CoreException) {
            rejected(e)
        } catch (e: IOException) {
            rejected(e)
        } catch (e: SecurityException) {
            rejected(e)
        }

    /** A search for a place searched for before replaces that one: the list holds the last of them. */
    private suspend fun keep(
        bytes: ByteArray,
        route: LoadedRoute,
        fetched: RouteSource.Fetched?,
    ): SavedRoute? {
        val searched = fetched?.searched ?: return shelf.keep(bytes, route, spare = fetched?.spare == true)
        return shelf.keep(bytes, route, searched.via, instead = earlier(route))
    }

    /** The bytes of a route, with its entry when it is a saved one. */
    private class RouteBytes(
        val bytes: ByteArray,
        val entry: SavedRoute? = null,
        val corrected: Boolean = false,
    )

    private suspend fun read(source: RouteSource): RouteBytes =
        when (source) {
            is RouteSource.Saved -> {
                val (entry, drawn) = shelf.open(source.id) ?: throw IOException("saved route is gone")
                val fixed =
                    when (source.corrected) {
                        true -> shelf.fixed(source.id, source.reversed) ?: throw IOException("the corrected version is gone")
                        false -> null
                        null -> shelf.fixed(source.id, source.reversed, ifChosen = true)
                    }
                RouteBytes(fixed ?: drawn, entry, corrected = fixed != null)
            }

            is RouteSource.Fetched -> {
                RouteBytes(source.bytes)
            }

            is RouteSource.Sample -> {
                RouteBytes(source.bytes)
            }

            is RouteSource.Picked -> {
                // A route the app wrote and calculated is a line like any other once it is brought in.
                val brought = readFromProvider(source.uri)
                RouteBytes(broughtInRoute(brought.direct()) ?: brought)
            }
        }

    /** One file of several. Null when its app does not give it. */
    suspend fun readPicked(uri: Uri): ByteArray? =
        try {
            readFromProvider(uri)
        } catch (e: IOException) {
            Log.w(TAG, "A file of several could not be read (${e.javaClass.simpleName})")
            null
        } catch (_: SecurityException) {
            // One file the other app denies does not keep the rest from being read.
            Log.w(TAG, "A file of several was denied")
            null
        }

    /** The name the other app gives a file, or null when it does not say. */
    suspend fun nameOfPicked(uri: Uri): String? = askProvider { resolver.displayName(uri) }

    /** A folder another app serves and the files in it, or null when it does not give them. */
    suspend fun folderPicked(uri: Uri): PickedFolder? = askProvider { resolver.folderAt(uri) }

    /** As with a read, an app that never answers is left waiting on its own. */
    private suspend fun <T> askProvider(question: () -> T): T? {
        val asking = scope.async(providers) { question() }
        val answer = withTimeoutOrNull(PROVIDER_LIMIT_MS) { asking.await() }
        asking.cancel()
        return answer
    }

    /**
     * Reads a file another app serves. That app is not trusted: it may fail in any way, or
     * never answer, and neither may crash this app or leave the screen waiting forever.
     */
    private suspend fun readFromProvider(uri: Uri): ByteArray {
        val reading = scope.async(providers) { resolver.readGuarded(uri) }
        // The wait ends on time even when the read itself is stuck inside the other app.
        val read = withTimeoutOrNull(PROVIDER_LIMIT_MS) { reading.await() }
        reading.cancel()
        return when (read) {
            is ProviderRead.Done -> read.bytes
            is ProviderRead.Failed -> throw read.error
            null -> throw IOException("the provider did not answer")
        }
    }

    /**
     * Keeps a route that comes from a backup, under the name the backup gives it. The file is
     * checked by the core like any other, and false says it was not a route or was not kept.
     */
    suspend fun restore(
        bytes: ByteArray,
        name: String?,
        folder: InFolder? = null,
    ): Boolean = restored(bytes, name, folder) != null

    /** As [restore], with the id the route has here. Null when it was not kept. */
    suspend fun restored(
        bytes: ByteArray,
        name: String?,
        folder: InFolder?,
    ): String? =
        try {
            // Looked at, not loaded: the route the driver has open stays the one a trip starts on.
            // The name is the backup's also when it has none, which is a name the user removed.
            // Without the core there is no library to check with. The check itself needs none of
            // the core's state, so it leaves the core's thread to a trip that may be running.
            val ready = withContext(dispatchers.core) { core() != null }
            val route = if (ready) withContext(dispatchers.compute) { routeInfo(bytes.direct()).toLoaded(false) } else null
            val kept = route?.let { shelf.keep(bytes, it.copy(name = name)) }
            if (kept != null && folder != null) {
                shelf.arrange { map { if (it.id == kept.id) it.copy(folder = folder) else it } }
            }
            kept?.id
        } catch (e: CoreException) {
            Log.w(TAG, "A route of the backup was rejected (${e.javaClass.simpleName})")
            null
        }

    /** Puts the file of a route the driver changed in the place of the one before. */
    suspend fun replace(
        id: String,
        bytes: ByteArray,
        name: String,
    ): Boolean =
        try {
            val route = withContext(dispatchers.compute) { routeInfo(bytes.direct()).toLoaded(false) }
            shelf.replace(id, bytes, route.copy(name = name))
        } catch (e: CoreException) {
            Log.w(TAG, "A changed route was rejected (${e.javaClass.simpleName})")
            false
        }

    /** Keeps the way of a recorded drive. It needs no core, which may be gone when the app is closed at its end. */
    suspend fun keepDriven(
        bytes: ByteArray,
        name: String?,
    ): SavedRoute? =
        try {
            val route = withContext(dispatchers.compute) { routeInfo(bytes.direct()).toLoaded(false) }
            shelf.keep(bytes, route.copy(name = name))
        } catch (e: CoreException) {
            Log.w(TAG, "A driven way was rejected (${e.javaClass.simpleName})")
            null
        }

    /**
     * A saved route as a drawing. One that was not planned here opens as its line, to be kept
     * as another route, and so does the corrected version when that is the one being used.
     * With [reversed] it is the line driven from its end to its start.
     */
    suspend fun reopen(
        id: String,
        reversed: Boolean,
    ): Reopened? {
        val (entry, drawn) = shelf.open(id) ?: return null
        val corrected = shelf.chosenLine(id, reversed)
        val bytes = corrected ?: drawn
        return try {
            withContext(dispatchers.compute) {
                val planned = if (corrected == null) readPlannedRoute(bytes.direct())?.toDrawing() else null
                val opened = planned ?: drawingOn(routeInfo(bytes.direct()).geometry)
                // A corrected version is written in the order driven.
                val drawing = if (reversed && corrected == null) opened?.turnedRound() else opened
                drawing?.let { Reopened(it.copy(name = entry.name.orEmpty()), bytes, id.takeIf { planned != null }) }
            }
        } catch (e: CoreException) {
            Log.w(TAG, "A route could not be changed (${e.javaClass.simpleName})")
            null
        }
    }

    private suspend fun parse(
        bytes: ByteArray,
        reversed: Boolean,
        corrected: Boolean,
    ): LoadedRoute? {
        val buffer = bytes.direct()
        val route =
            withContext(dispatchers.core) {
                // A corrected version is written in the order driven.
                val loaded = core()?.loadRoute(buffer, reversed && !corrected)?.toLoaded(reversed)?.copy(corrected = corrected)
                // Turned round, a road route ends where it started, which is no destination.
                loaded?.copy(calculated = !reversed && isRoadRouteFile(bytes.direct()))
            }
        // A file that does not open leaves the route on the screen with its sounds.
        if (route != null) withContext(dispatchers.io) { keepSounds(bytes) }
        return route
    }
}

/** Keeps the sounds of the notes in a route file being opened. */
internal fun keptBy(
    sounds: NoteSounds,
    state: StateFlow<UiState>,
): (ByteArray) -> Unit = { route -> sounds.take(route, state.value.phase == Phase.Driving) }

/** The bindings pass the file to Rust without copying it, which needs a direct buffer. */
internal fun ByteArray.direct(): ByteBuffer =
    ByteBuffer.allocateDirect(size).apply {
        put(this@direct)
        flip()
    }

private fun RouteInfo.toLoaded(reversed: Boolean) =
    LoadedRoute(
        name = name,
        lengthMeters = lengthM,
        turns = turns.toInt(),
        line = geometry,
        along = geometryAlongM,
        load = load,
        places = places.map { it.position },
        stops = stops.map { stop -> PlacePin(stop, places.firstOrNull { it.position == stop }?.name) },
        reversed = reversed,
        notes = notes,
        seconds = timeS,
        endStreet = endStreet?.let(::cleanName),
    )

/** Where a route comes from when it is opened. */
internal sealed interface RouteSource {
    data class Picked(
        val uri: Uri,
    ) : RouteSource

    data class Saved(
        val id: String,
        /** Driven from the end of the file to its start. */
        val reversed: Boolean = false,
        /** The corrected version kept beside the file, or the line as drawn. Null for the one the driver left it on. */
        val corrected: Boolean? = null,
    ) : RouteSource

    /** A route a service calculated, as the route file it was written into. */
    class Fetched(
        val bytes: ByteArray,
        /** Set when the driver searched for it. A route that replaces one under way is no search. */
        val searched: Searched? = null,
        /** Whether it replaces the route under way, for as long as the trip lasts. */
        val spare: Boolean = false,
    ) : RouteSource

    /** The route that comes with the app, to see a trip without driving. It is not kept with the driver's. */
    class Sample(
        val bytes: ByteArray,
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

/** What is at [uri], or null when it is too large or its app does not give it. */
internal suspend fun ContentResolver.readOrNull(uri: Uri): ByteArray? = (readGuarded(uri) as? ProviderRead.Done)?.bytes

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

/**
 * How many files of other apps are read at once. A stuck one keeps its place until the other app
 * lets go, so there are places enough for a few stuck ones not to shut out a file from an app
 * that answers.
 */
private const val PROVIDER_READS = 8
