package app.drawnway.ui

import com.google.gson.JsonParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DrivingStyleLoaderTest {
    @Test
    fun keepsTheConfiguredStyleWhenItLoads() =
        runTest {
            val requests = mutableListOf<String>()
            val loaded = loadDrivingStyle("preferred") { uri -> uri.also(requests::add) }
            assertEquals("preferred", loaded)
            assertEquals(listOf("preferred"), requests)
        }

    @Test
    fun aLoadFailureTriesTheBundledStyleAtMostTwice() =
        runTest {
            val requests = mutableListOf<String>()
            val loaded =
                loadDrivingStyle<String>("preferred") { uri ->
                    requests.add(uri)
                    null
                }
            assertNull(loaded)
            assertEquals(listOf("preferred", ROUTE_ONLY_STYLE, ROUTE_ONLY_STYLE), requests)
        }

    @Test
    fun aLateFailureOfTheReplacedRequestDoesNotLoseTheBundledStyle() =
        runTest {
            var bundledTries = 0
            val loaded =
                loadDrivingStyle("preferred") { uri ->
                    if (uri == "preferred" || bundledTries++ == 0) null else uri
                }
            assertEquals(ROUTE_ONLY_STYLE, loaded)
        }

    @Test
    fun anUnresponsiveProviderFallsBackWithoutWaitingForNetwork() =
        runTest {
            val loaded =
                loadDrivingStyle("preferred") { uri ->
                    if (uri == "preferred") awaitCancellation()
                    uri
                }
            assertEquals(ROUTE_ONLY_STYLE, loaded)
        }

    @Test
    fun cancellingTheCallerNeverStartsAnotherStyle() =
        runTest {
            val requests = mutableListOf<String>()
            val job =
                launch {
                    loadDrivingStyle<String>("preferred") { uri ->
                        requests.add(uri)
                        awaitCancellation()
                    }
                }
            testScheduler.runCurrent()
            job.cancelAndJoin()
            assertEquals(listOf("preferred"), requests)
        }

    @Test
    fun aMapThatWasNotReadyInTimeIsTriedAgainAndReplacesTheOneWithOnlyTheRoute() =
        runTest {
            var tries = 0
            val shown = mutableListOf<String?>()
            keepDrivingStyle("preferred", { uri ->
                if (uri == "preferred" && tries++ == 0) awaitCancellation()
                uri
            }) { shown += it }
            assertEquals(listOf(null, ROUTE_ONLY_STYLE, null, "preferred"), shown)
        }

    @Test
    fun aLaterTryWaitsForTheFingerThatDrawsOnTheMap() =
        runTest {
            var tries = 0
            val lifted = CompletableDeferred<Unit>()
            val shown = mutableListOf<String?>()
            val load: suspend (String) -> String? = { uri -> uri.takeIf { it != "preferred" || tries++ > 0 } }
            val job = launch { keepDrivingStyle("preferred", load, lifted::await) { shown += it } }
            advanceTimeBy(600_000)
            assertEquals(listOf(null, ROUTE_ONLY_STYLE), shown)
            lifted.complete(Unit)
            job.join()
            assertEquals(listOf(null, ROUTE_ONLY_STYLE, null, "preferred"), shown)
        }

    @Test
    fun aMapReadyAtOnceIsNotAskedForAgain() =
        runTest {
            val requests = mutableListOf<String>()
            keepDrivingStyle("preferred", { uri -> uri.also(requests::add) }) { }
            assertEquals(listOf("preferred"), requests)
        }

    @Test
    fun aMapThatNeverLoadsLeavesTheRouteOnTheScreen() =
        runTest {
            val shown = mutableListOf<String?>()
            keepDrivingStyle("preferred", { uri -> uri.takeIf { it != "preferred" } }) { shown += it }
            assertEquals(ROUTE_ONLY_STYLE, shown.last())
            assertEquals(6, shown.count { it != null })
        }

    @Test
    fun thePackagedFallbackNeedsNoNetworkResources() {
        val file = File("src/main/assets", ROUTE_ONLY_STYLE.removePrefix("asset://"))
        val style = file.bufferedReader().use { JsonParser.parseReader(it).asJsonObject }
        assertTrue(style.getAsJsonObject("sources").entrySet().isEmpty())
        assertFalse(style.has("glyphs"))
        assertFalse(style.has("sprite"))
        val layer = style.getAsJsonArray("layers").single().asJsonObject
        assertEquals("background", layer.get("type").asString)
    }
}
