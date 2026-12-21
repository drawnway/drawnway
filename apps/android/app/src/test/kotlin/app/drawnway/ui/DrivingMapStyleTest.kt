package app.drawnway.ui

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
            val roads = style.layers().filter { it.get("source-layer")?.asString == "transportation" }
            for ((zoom, count) in visibleCounts) {
                val visible = roads.filter { it.get("minzoom").asInt <= zoom }
                assertEquals(streets.takeLast(count), visible.map { it.get("id").asString })
            }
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

    private fun JsonObject.layers() = getAsJsonArray("layers").map { it.asJsonObject }
}
