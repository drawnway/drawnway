package app.drawnway

import okhttp3.Call
import okhttp3.Dispatcher
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.Source
import okio.buffer
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/** What the map library sets on its own client. Kept, so the map loads as it always did. */
private const val REQUESTS_PER_HOST = 20

/**
 * What one download may still read from the network. Bytes are set aside before they are read
 * and the unused ones handed back, so however many answers arrive at once, the app never reads
 * a byte past the limit.
 */
internal class Allowance(
    bytes: Long,
) {
    private val left = AtomicLong(bytes)

    fun spent(): Boolean = left.get() <= 0

    fun left(): Long = left.get()

    /** Sets aside up to [wanted] bytes and says how many may be read now. None when all are taken. */
    fun reserve(wanted: Long): Long {
        while (true) {
            val now = left.get()
            val granted = minOf(wanted, now)
            if (granted <= 0) return 0
            if (left.compareAndSet(now, now - granted)) return granted
        }
    }

    fun giveBack(bytes: Long) {
        if (bytes > 0) left.addAndGet(bytes)
    }
}

/**
 * The allowance of the download under way, if there is one. The map library says what it
 * brought only after it arrived, so the count is kept where the bytes are read. Everything the
 * map asks for while a download runs is counted, the tiles on screen too: the server sees one
 * app either way.
 *
 * Read on the threads of the network and set on the main thread. Each download has its own
 * allowance, so an answer of the last one that is still arriving takes nothing from the next.
 */
internal class DownloadBudget {
    @Volatile
    var current: Allowance? = null
        private set

    fun open(bytes: Long) {
        current = Allowance(bytes)
    }

    fun close() {
        current = null
    }

    /** Whether a download is under way and has read all it may. */
    fun spent(): Boolean = current?.spent() == true
}

/**
 * An answer from the network, read only as far as the download it began under may. It stays
 * under that download's allowance to its end: the map library stops a download a moment after
 * it is told to, so an answer can still be arriving when the count is closed, or when the next
 * download has opened its own. What the system took off the wire before the app read it, a few
 * kilobytes per connection, is beyond any app's reach.
 */
internal class CountedSource(
    source: Source,
    budget: DownloadBudget,
) : ForwardingSource(source) {
    private val allowance = budget.current

    override fun read(
        sink: Buffer,
        byteCount: Long,
    ): Long {
        if (allowance == null) return super.read(sink, byteCount)
        val granted = allowance.reserve(byteCount)
        if (granted <= 0) throw IOException(SPENT)
        val read =
            try {
                super.read(sink, granted)
            } catch (e: IOException) {
                allowance.giveBack(granted)
                throw e
            }
        allowance.giveBack(granted - read.coerceAtLeast(0))
        return read
    }
}

private const val SPENT = "The map download reached its limit"

/** Refuses a request once the allowance is spent, and stops reading an answer at the limit. */
internal class BudgetInterceptor(
    private val budget: DownloadBudget,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        if (budget.spent()) throw IOException(SPENT)
        val response = chain.proceed(chain.request())
        val body = response.body ?: return response
        val counted = CountedSource(body.source(), budget).buffer()
        return response.newBuilder().body(counted.asResponseBody(body.contentType(), body.contentLength())).build()
    }
}

/** The client the map library makes its requests with: its own settings, plus the count. */
internal fun mapClient(
    budget: DownloadBudget,
    phone: Interceptor,
): Call.Factory =
    OkHttpClient
        .Builder()
        .dispatcher(Dispatcher().apply { maxRequestsPerHost = REQUESTS_PER_HOST })
        // Before the network: what the device has is neither asked for nor counted.
        .addInterceptor(phone)
        // On the network side, so the bytes counted are the ones that crossed it.
        .addNetworkInterceptor(BudgetInterceptor(budget))
        .build()
