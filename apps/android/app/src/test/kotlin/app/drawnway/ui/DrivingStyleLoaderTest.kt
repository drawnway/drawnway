package app.drawnway.ui

import com.google.gson.JsonParser
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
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
