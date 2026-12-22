package app.drawnway

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteLinkTest {
    @Test
    fun onlyTheAppsOwnRouteAddressIsALink() {
        assertTrue(isRouteLink("drawnway", "route"))
        assertFalse(isRouteLink("content", "route"))
        assertFalse(isRouteLink("drawnway", "settings"))
        assertFalse(isRouteLink(null, null))
    }
}
