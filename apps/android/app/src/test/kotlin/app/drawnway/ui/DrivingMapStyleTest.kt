package app.drawnway.ui

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DrivingMapStyleTest {
    private val styles =
        listOf("day", "night").map { theme ->
            File("src/main/assets/styles/driving-$theme.json").bufferedReader().use {
                JsonParser.parseReader(it).asJsonObject
            }
        }

    @Test
    fun bothThemesRevealSmallerRoadsAsTheDriverZoomsIn() {
        val streets = listOf("service-roads", "local-roads", "connecting-roads", "primary-roads", "highways")
        val visibleCounts = mapOf(4 to 1, 6 to 2, 8 to 3, 11 to 4, 14 to 5)
        for (style in styles) {
            val roads = style.layers().filter { it.get("id").asString in streets }
            for ((zoom, count) in visibleCounts) {
                val visible = roads.filter { it.get("minzoom").asInt <= zoom }
                assertEquals(streets.takeLast(count), visible.map { it.get("id").asString })
            }
        }
    }

    @Test
    fun everyRoadHasAnEdgeUnderAllRoadsAndOneWayStreetsShowTheirDirectionUpClose() {
        for (style in styles) {
            val ids = style.layers().map { it.get("id").asString }
            val roads = ids.filter { it.endsWith("-roads") || it == "highways" }
            // An edge drawn over a road would cut a line across every crossing.
            assertEquals(roads.map { "$it-edge" }, ids.filter { it.endsWith("-edge") })
            assertTrue(ids.indexOf(roads.last() + "-edge") < ids.indexOf(roads.first()))
            val oneWay = style.layers().single { it.get("id").asString == "one-way" }
            assertEquals(16, oneWay.get("minzoom").asInt)
            // The arrow lies along the street, whichever way the map is turned.
            val arrow = oneWay.getAsJsonObject("layout")
            assertEquals("map", arrow.get("icon-rotation-alignment").asString)
            assertEquals(ONE_WAY_IMAGE, arrow.get("icon-image").asString)
            assertTrue(ids.indexOf("one-way") < ids.indexOf("road-names"))
        }
    }

    @Test
    fun themesHaveDistinctBackgroundsAndLeaveRoomForTheRouteOverlay() {
        val backgrounds =
            styles.map { style ->
                assertFalse(style.getAsJsonObject("sources").has("dw-route"))
                val layers = style.layers()
                assertFalse(layers.any { it.get("id").asString in setOf("dw-route-line", "dw-route-casing") })
                val background = layers.single { it.get("type").asString == "background" }
                background.getAsJsonObject("paint").get("background-color")
            }
        assertNotEquals(backgrounds.first(), backgrounds.last())
    }

    @Test
    fun theStylesNameOneFontSoThatAnOfflineMapStaysSmall() {
        val fonts = styles.flatMap { it.layers() }.mapNotNull { it.getAsJsonObject("layout")?.get("text-font") }.distinct()
        assertEquals(listOf("[\"Noto Sans Regular\"]"), fonts.map { it.toString() })
    }

    @Test
    fun bothThemesDrawTheSameThingsInTheSameOrder() {
        val (day, night) = styles.map { style -> style.layers().map { listOf(it["id"], it["filter"], it["minzoom"], it["layout"]) } }
        assertEquals(day, night)
    }

    @Test
    fun roadNumbersUseThePictureTheAppDraws() {
        for (style in styles) {
            val numbers = style.layers().single { it.get("id").asString == "road-numbers" }
            assertEquals(ROAD_NUMBER_IMAGE, numbers.getAsJsonObject("layout").get("icon-image").asString)
        }
    }

    private fun JsonObject.layers() = getAsJsonArray("layers").map { it.asJsonObject }
}
