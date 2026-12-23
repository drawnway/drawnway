package app.drawnway.nav

import app.drawnway.core.MapNoteOutcome
import app.drawnway.core.MapNoteRequest
import app.drawnway.core.mapNoteOutcome
import app.drawnway.direct
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

private const val NOTE_TIMEOUT_S = 20L

/** One byte more than the core accepts, so that it can tell an answer that is too long. */
private const val MAX_NOTE_ANSWER_BYTES = 64L * 1024 + 1
private val FORM = "application/x-www-form-urlencoded".toMediaType()

/** A note posted twice stays twice, so nothing here sends a request again by itself. */
internal fun noteClient(): OkHttpClient =
    OkHttpClient
        .Builder()
        .callTimeout(NOTE_TIMEOUT_S, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

/** What became of a note. */
internal sealed interface NoteSending {
    /** The server was never reached, so there is no note. */
    data object NoConnection : NoteSending

    data class Answered(
        val outcome: MapNoteOutcome,
    ) : NoteSending
}

/** Sends one map note, once, with no account. */
internal class NoteService(
    /** Says which app is asking, as the service requires. */
    private val agent: String,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val client: Call.Factory = noteClient(),
    private val read: (UShort, ByteArray) -> MapNoteOutcome = { code, bytes -> mapNoteOutcome(code, bytes.direct()) },
) {
    suspend fun send(note: MapNoteRequest): NoteSending {
        val request =
            Request
                .Builder()
                .url(note.url)
                .header("User-Agent", agent)
                .post(note.body.toRequestBody(FORM))
                .build()
        return try {
            client.newCall(request).answered(io, ::sending)
        } catch (_: UnknownHostException) {
            NoteSending.NoConnection
        } catch (_: ConnectException) {
            NoteSending.NoConnection
        } catch (_: IOException) {
            // The note may have arrived and only its answer been lost.
            NoteSending.Answered(MapNoteOutcome.UNREADABLE)
        }
    }

    private fun sending(response: Response): NoteSending =
        NoteSending.Answered(read(response.code.toUShort(), response.peekBody(MAX_NOTE_ANSWER_BYTES).bytes()))
}
