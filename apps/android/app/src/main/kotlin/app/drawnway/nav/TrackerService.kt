package app.drawnway.nav

import app.drawnway.TrackerProblem
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

private const val TIMEOUT_S = 15L

/** An answer larger than this is not a position or a list of devices. The core refuses it too. */
private const val MAX_ANSWER_BYTES = 1L * 1024 * 1024
private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_FORBIDDEN = 403

internal sealed interface TrackerReply {
    class Answer(
        val bytes: ByteArray,
    ) : TrackerReply

    class Failed(
        val problem: TrackerProblem,
    ) : TrackerReply
}

/** A redirect is not followed: the token goes to the server the driver typed and nowhere else. */
private fun trackerClient(): OkHttpClient =
    OkHttpClient
        .Builder()
        .callTimeout(TIMEOUT_S, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

/** Asks the driver's own Traccar server, once for each thing the driver asks. */
internal class TrackerService(
    private val agent: String,
    private val io: CoroutineDispatcher,
    private val client: Call.Factory = trackerClient(),
) {
    suspend fun devices(
        server: HttpUrl,
        token: String,
    ): TrackerReply = ask(server.newBuilder().addPathSegments("api/devices").build(), token)

    /** With no time range the server answers with the last position only. */
    suspend fun position(
        server: HttpUrl,
        token: String,
        deviceId: Long,
    ): TrackerReply =
        ask(
            server
                .newBuilder()
                .addPathSegments("api/positions")
                .addQueryParameter("deviceId", deviceId.toString())
                .build(),
            token,
        )

    private suspend fun ask(
        url: HttpUrl,
        token: String,
    ): TrackerReply {
        val request =
            Request
                .Builder()
                .url(url)
                .header("Authorization", "Bearer $token")
                .header("Accept", "application/json")
                .header("User-Agent", agent)
                .build()
        return try {
            runInterruptible(io) { send(request) }
        } catch (_: IOException) {
            // A request dropped by forgetting can fail this way too, and then has nothing to tell.
            currentCoroutineContext().ensureActive()
            TrackerReply.Failed(TrackerProblem.Unreachable)
        }
    }

    private fun send(request: Request): TrackerReply =
        client.newCall(request).execute().use { response ->
            when {
                response.code == HTTP_UNAUTHORIZED || response.code == HTTP_FORBIDDEN -> {
                    TrackerReply.Failed(TrackerProblem.TokenRefused)
                }

                !response.isSuccessful -> {
                    TrackerReply.Failed(TrackerProblem.BadAnswer)
                }

                else -> {
                    val source = response.body?.source()
                    // One byte more than allowed is asked for, to tell a large answer from a full one.
                    val small = source != null && !source.request(MAX_ANSWER_BYTES + 1)
                    if (source != null && small) {
                        TrackerReply.Answer(source.readByteArray())
                    } else {
                        TrackerReply.Failed(TrackerProblem.BadAnswer)
                    }
                }
            }
        }
}
