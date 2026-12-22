package app.drawnway

import okhttp3.Call
import okhttp3.Dispatcher
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/** What the map library sets on its own client. Kept, so the map loads as it always did. */
private const val REQUESTS_PER_HOST = 20

/**
 * How many bytes the map server may still be asked for by the download under way. The map
 * library says what it brought only after it arrived, so the count is kept where the bytes
 * come in. Everything the map asks for while a download runs is counted, the tiles on screen
 * too: the server sees one app either way.
 *
 * Read on the threads of the network and set on the main thread.
 */
internal class DownloadBudget {
    private val left = AtomicLong(0)

    @Volatile
    private var counting = false

    fun open(bytes: Long) {
        left.set(bytes)
        counting = true
    }

    fun close() {
        counting = false
    }

    /** Whether a download is under way and has used all it may. */
    fun spent(): Boolean = counting && left.get() <= 0

    /** Counts bytes that arrived. False when they pass what the download may take. */
    fun take(bytes: Long): Boolean = !counting || left.addAndGet(-bytes) >= 0
}

/** Refuses a request once the budget is spent, and cuts an answer short the moment it passes it. */
internal class BudgetInterceptor(
    private val budget: DownloadBudget,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        if (budget.spent()) throw IOException(SPENT)
        val response = chain.proceed(chain.request())
        val body = response.body ?: return response
        val counted =
            object : ForwardingSource(body.source()) {
                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long {
                    val read = super.read(sink, byteCount)
                    if (read > 0 && !budget.take(read)) throw IOException(SPENT)
                    return read
                }
            }
        return response.newBuilder().body(counted.buffer().asResponseBody(body.contentType(), body.contentLength())).build()
    }

    private companion object {
        const val SPENT = "The map download reached its limit"
    }
}

/** The client the map library makes its requests with: its own settings, plus the count. */
internal fun mapClient(budget: DownloadBudget): Call.Factory =
    OkHttpClient
        .Builder()
        .dispatcher(Dispatcher().apply { maxRequestsPerHost = REQUESTS_PER_HOST })
        // On the network side, so the bytes counted are the ones that crossed it.
        .addNetworkInterceptor(BudgetInterceptor(budget))
        .build()
