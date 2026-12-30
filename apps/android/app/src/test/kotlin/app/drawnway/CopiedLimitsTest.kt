package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * The app stops the driver at the limits the core refuses at, and says so before anything is lost. The
 * core owns each of them. The app has a copy, as native code cannot be called for a constant: here the
 * two are compared where they are written.
 */
class CopiedLimitsTest {
    @Test
    fun theLimitsOfTheAppAreThoseOfTheCore() {
        val different =
            COPIES.mapNotNull { (app, core) ->
                val (ours, theirs) = valueIn("drawnway.sources", app) to valueIn("drawnway.core", core)
                "$app is $ours, $core is $theirs".takeIf { ours != theirs }
            }
        assertEquals(emptyList<String>(), different)
    }

    /** The number a constant is given, from `file:NAME`. One that is not found, or is not a plain number, fails the test. */
    private fun valueIn(
        root: String,
        constant: String,
    ): Double {
        val (file, name) = constant.split(":")
        val source = File(checkNotNull(System.getProperty(root)) { "no $root" }, file).readText()
        // From the start of the line, so that one in a comment does not count. A line of Rust goes on up to the `;`.
        val end = if (file.endsWith(".rs")) ";" else "$"
        val written =
            Regex("""^(?:[a-z()]+ )*const (?:val )?$name(?:: \w+)? = ([\d_.]+)$end""", RegexOption.MULTILINE).findAll(source).toList()
        return checkNotNull(written.singleOrNull()) { "$constant is not one constant" }
            .groupValues[1]
            .replace("_", "")
            .toDouble()
    }

    private companion object {
        val COPIES =
            listOf(
                "RoadAvoid.kt:MAX_AVOIDED" to "dw-route/src/request.rs:MAX_AVOIDED",
                "RoadAvoid.kt:END_CLEAR_M" to "dw-route/src/avoid_street.rs:END_CLEAR_M",
                "AvoidStreet.kt:MAX_AVOIDED_STREETS" to "dw-route/src/avoid_street.rs:MAX_AVOIDED_STREETS",
                "RouteLibrary.kt:MAX_NAME_CHARS" to "dw-route/src/xml.rs:MAX_NAME_CHARS",
                "RoadPlan.kt:MAX_STOPS" to "dw-route/src/road.rs:MAX_STOPS",
                "KeptAvoided.kt:MAX_KEPT_AVOIDED" to "dw-route/src/refused.rs:MAX_REFUSED_SPOTS",
                "RefusedList.kt:MAX_KEPT_AREAS" to "dw-route/src/refused.rs:MAX_REFUSED_AREAS",
                "RefusedList.kt:MIN_CORNERS" to "dw-geo/src/polygon.rs:MIN_CORNERS",
                "RefusedList.kt:MAX_CORNERS" to "dw-geo/src/polygon.rs:MAX_CORNERS",
                "OwnAlertStore.kt:MAX_OWN_ALERTS" to "dw-app/src/own_alerts.rs:MAX_OWN_ALERTS",
                "MissedTurns.kt:MISSED_TURNS_KEPT" to "dw-nav/src/missed.rs:MAX_MISSED_TURNS",
                "MissedTurns.kt:SAME_TURN_M" to "dw-nav/src/missed.rs:SAME_PLACE_M",
                "ui/JunctionQuery.kt:MAX_ROADS" to "dw-nav/src/junction.rs:MAX_ROADS",
                "Drawing.kt:MAX_DRAWN_POINTS" to "dw-route/src/planned.rs:MAX_PLAN_POINTS",
            )
    }
}
