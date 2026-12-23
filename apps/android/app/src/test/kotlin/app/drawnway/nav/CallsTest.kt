package app.drawnway.nav

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch

class CallsTest {
    /** As a read from a socket: an interrupt does not end it, only the call being cancelled does. */
    @Test(timeout = 10_000)
    fun aCallNobodyWaitsForIsCancelledWhileItIsStillReading() =
        runBlocking {
            val reading = CompletableDeferred<Unit>()
            val cancelled = CountDownLatch(1)
            val listener =
                object : EventListener() {
                    override fun canceled(call: Call) = cancelled.countDown()
                }
            val stuck =
                Interceptor {
                    reading.complete(Unit)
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
            val call = client.newCall(Request.Builder().url("https://route.invalid/").build())
            val asking = launch { call.answered(Dispatchers.IO) { it.code } }
            reading.await()
            asking.cancelAndJoin()
            assertTrue(call.isCanceled())
        }
}
