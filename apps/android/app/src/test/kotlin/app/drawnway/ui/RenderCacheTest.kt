package app.drawnway.ui

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.Executors

class RenderCacheTest {
    private var renders = 0

    private fun lengthCache(
        maxEntries: Int,
        dispatcher: CoroutineDispatcher,
    ) = RenderCache<String, Int>(maxEntries, dispatcher) { key ->
        renders++
        key.length
    }

    @Test
    fun aMissIsDrawnOnTheGivenDispatcherNotOnTheCaller() =
        runTest {
            val drawing = Executors.newSingleThreadExecutor { Thread(it, "test-draw") }.asCoroutineDispatcher()
            try {
                var drawnOn = ""
                val cache =
                    RenderCache<String, Int>(4, drawing) { key ->
                        drawnOn = Thread.currentThread().name
                        key.length
                    }
                cache.get("abc")
                assertEquals("test-draw", drawnOn)
                assertNotEquals("test-draw", Thread.currentThread().name)
            } finally {
                drawing.close()
            }
        }

    @Test
    fun aHitIsNotDrawnAgain() =
        runTest {
            val cache = lengthCache(4, StandardTestDispatcher(testScheduler))
            cache.get("abc")
            cache.get("abc")
            assertEquals(1, renders)
        }

    @Test
    fun peekSeesOnlyWhatWasDrawn() =
        runTest {
            val cache = lengthCache(4, StandardTestDispatcher(testScheduler))
            assertNull(cache.peek("abc"))
            cache.get("abc")
            assertEquals(3, cache.peek("abc"))
        }

    @Test
    fun theEntryUnusedForLongestIsDroppedWhenFull() =
        runTest {
            val cache = lengthCache(2, StandardTestDispatcher(testScheduler))
            cache.get("a")
            cache.get("bb")
            cache.get("a")
            cache.get("ccc")
            assertNull(cache.peek("bb"))
            assertEquals(1, cache.peek("a"))
        }
}
