package app.drawnway.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The contrasts of the shipped map, by the formula of the WCAG. */
class MapContrastTest {
    private class MapStyle(
        theme: String,
    ) {
        private val layers =
            JsonParser
                .parseString(File("src/main/assets/styles/driving-$theme.json").readText())
                .asJsonObject
                .getAsJsonArray("layers")
                .map { it.asJsonObject }

        private fun paint(
            layer: String,
            property: String,
        ): JsonElement = layers.first { it.get("id").asString == layer }.getAsJsonObject("paint").get(property)

        val land: Color = paint("land", "background-color").color()

        /** The color of a kind of road close up, where the driver follows the route. */
        fun road(layer: String): Color = paint(layer, "line-color").let { if (it is JsonArray) it.last() else it }.color()

        /** The same from afar. */
        fun farRoad(layer: String): Color = paint(layer, "line-color").asJsonArray[FIRST_STOP].color()

        /** The zooms between which the color goes from the far one to the near one. */
        fun zooms(layer: String): List<Int> =
            paint(layer, "line-color").asJsonArray.let { listOf(it[FIRST_STOP - 1].asInt, it[FIRST_STOP + 1].asInt) }

        fun shades(layer: String): Int = colorsIn(paint(layer, "line-color")).size

        /** Every color the ground, the water and the roads are filled with. */
        fun fills(): Set<Color> = layers.filter { it.isUnderRoute() }.flatMap { it.getAsJsonObject("paint").colors() }.toSet()

        private fun JsonObject.isUnderRoute() = get("id").asString in ROADS || get("type").asString in setOf("background", "fill")

        private fun JsonObject.colors(): List<Color> =
            entrySet().filter { it.key.endsWith("-color") && "outline" !in it.key }.flatMap { colorsIn(it.value) }

        private fun colorsIn(value: JsonElement): List<Color> =
            when {
                value is JsonArray -> value.flatMap(::colorsIn)
                value.isJsonPrimitive && value.asString.startsWith("#") -> listOf(value.color())
                else -> emptyList()
            }

        private fun JsonElement.color() = Color(asString.removePrefix("#").toLong(HEX) or OPAQUE)
    }

    private val day = MapStyle("day")
    private val night = MapStyle("night")

    private fun contrast(
        one: Color,
        other: Color,
    ): Double {
        val (dark, light) = listOf(one.luminance(), other.luminance()).sorted()
        return (light + 0.05) / (dark + 0.05)
    }

    private fun assertContrast(
        least: Double,
        one: Color,
        other: Color,
    ) {
        val found = contrast(one, other)
        assertTrue("$found is under $least", found >= least)
    }

    @Test
    fun streetsAndMainRoadsStandOutFromTheGroundByDay() {
        assertContrast(1.5, day.road("local-roads"), day.land)
        assertContrast(1.35, day.road("primary-roads"), day.land)
    }

    @Test
    fun theRouteStandsOutFromTheMap() {
        assertContrast(7.0, RouteViolet, day.land)
        assertContrast(7.0, RouteVioletNight, night.land)
        assertContrast(3.0, RouteVioletNight, night.road("highways"))
    }

    @Test
    fun theRouteReadsOnEveryColorItCanCross() {
        assertTrue(day.fills().size > ROADS.size)
        for (fill in day.fills()) {
            assertTrue("violet by day", contrast(RouteViolet, fill) >= 4.3)
            assertTrue("blue by day", contrast(RouteBlue, fill) >= 3.0)
        }
        for (fill in night.fills()) {
            // The lightest street is where it is least, and the dark casing lies between the two.
            assertTrue("violet by night", contrast(RouteVioletNight, fill) >= 3.1)
            assertTrue("blue by night", contrast(RouteBlueNight, fill) >= 3.0)
        }
    }

    @Test
    fun smallRoadsFadeFromAfarByDayAndMainRoadsDoNot() {
        for (layer in listOf("service-roads", "local-roads", "connecting-roads")) {
            assertEquals(listOf(13, 16), day.zooms(layer))
            assertTrue(layer, contrast(day.farRoad(layer), day.land) < contrast(day.road(layer), day.land))
        }
        assertEquals(1, day.shades("highways"))
    }

    private companion object {
        val ROADS = setOf("service-roads", "local-roads", "connecting-roads", "primary-roads", "highways")
        const val FIRST_STOP = 4
        const val HEX = 16
        const val OPAQUE = 0xFF000000L
    }
}
