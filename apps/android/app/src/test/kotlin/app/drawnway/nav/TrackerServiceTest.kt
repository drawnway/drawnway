package app.drawnway.nav

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch

class TrackerServiceTest {
    /** As a read from a socket: an interrupt does not end it, only the call being cancelled does. */
    @Test(timeout = 10_000)
    fun forgettingCancelsTheRequestThatCarriesTheToken() =
        runBlocking {
            val reading = CompletableDeferred<Call>()
            val cancelled = CountDownLatch(1)
            val listener =
                object : EventListener() {
                    override fun canceled(call: Call) = cancelled.countDown()
                }
            val stuck =
                Interceptor { chain ->
                    reading.complete(chain.call())
                    while (cancelled.count > 0) {
                        try {
                            cancelled.await()
                        } catch (_: InterruptedException) {
                            continue
                        }
                    }
                    throw IOException("Canceled")
                }
            val client =
                OkHttpClient
                    .Builder()
                    .eventListener(listener)
                    .addInterceptor(stuck)
                    .build()
            val service = TrackerService("Drawnway/test", Dispatchers.IO, client)
            val asking = launch { service.devices("https://tracker.invalid/".toHttpUrl(), "token") }
            val call = reading.await()
            asking.cancelAndJoin()
            assertTrue(call.isCanceled())
        }
}
