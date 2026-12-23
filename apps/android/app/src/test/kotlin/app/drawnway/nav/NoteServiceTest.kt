package app.drawnway.nav

import app.drawnway.core.MapNoteOutcome
import app.drawnway.core.MapNoteRequest
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Nothing here reaches the network: an interceptor answers before a connection is made. */
class NoteServiceTest {
    private val note = MapNoteRequest("https://example.invalid/notes.json", "lat=1&lon=2&text=x")
    private val asked = mutableListOf<Request>()

    private fun client(answer: (Request) -> Response) =
        noteClient()
            .newBuilder()
            .addInterceptor(
                Interceptor { chain ->
                    asked += chain.request()
                    answer(chain.request())
                },
            ).build()

    private fun response(
        request: Request,
        code: Int,
    ) = Response
        .Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("")
        .body("answer".toResponseBody())
        .build()

    @Test
    fun oneSendIsOnePostAndTheStatusAndAnswerAreHandedToTheCore() =
        runTest {
            val read = mutableListOf<Pair<Int, String>>()
            val service =
                NoteService("Test/1", StandardTestDispatcher(testScheduler), client { response(it, 429) }) { status, bytes ->
                    read += status.toInt() to bytes.decodeToString()
                    MapNoteOutcome.TOO_MANY
                }
            assertEquals(NoteSending.Answered(MapNoteOutcome.TOO_MANY), service.send(note))
            assertEquals(listOf(429 to "answer"), read)
            val request = asked.single()
            assertEquals("POST", request.method)
            assertEquals("Test/1", request.header("User-Agent"))
            val body = Buffer().also { request.body?.writeTo(it) }.readUtf8()
            assertEquals(note.body, body)
        }

    @Test
    fun aFailedConnectionIsToldAndNotTriedAgain() =
        runTest {
            val service =
                NoteService("Test/1", StandardTestDispatcher(testScheduler), client { throw UnknownHostException("offline") }) { _, _ ->
                    MapNoteOutcome.SENT
                }
            assertEquals(NoteSending.NoConnection, service.send(note))
            assertEquals(1, asked.size)
        }

    @Test
    fun aNoteWhoseAnswerWasLostMayBeThereAlready() =
        runTest {
            val service =
                NoteService("Test/1", StandardTestDispatcher(testScheduler), client { throw SocketTimeoutException("timeout") }) { _, _ ->
                    MapNoteOutcome.SENT
                }
            assertEquals(NoteSending.Answered(MapNoteOutcome.UNREADABLE), service.send(note))
        }
}
