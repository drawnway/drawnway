package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Test

class RouteShortcutsTest {
    private fun saved(
        id: String,
        name: String?,
    ) = SavedRoute(id, name, lengthMeters = 900.0, turns = 2, addedAtMillis = 1)

    @Test
    fun onlyAShortcutWhoseRouteHasANewNameIsWrittenAgain() {
        val pinned = mapOf("a" to "Loop", "b" to "Coast", "c" to "Hills", "gone" to "Old")
        val routes = listOf(saved("a", "Loop"), saved("b", "Coast road"), saved("c", null), saved("d", "Never pinned"))

        assertEquals(mapOf("b" to "Coast road", "c" to "No name"), renamedShortcuts(pinned, routes) { it ?: "No name" })
    }
}
