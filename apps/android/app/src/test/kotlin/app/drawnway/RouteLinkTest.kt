package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    @Test
    fun aLinkIsFoundInTheTextOfAChatAndIsNotReadAsAPlace() {
        val text = "Look at this: drawnway://route?v=1#abc-_9\nSee you there"
        assertEquals("drawnway://route?v=1#abc-_9", sharedRouteLink(text))
        assertNull(handedText(viewed = null, shared = text))
        assertNull(sharedRouteLink("-23.56, -46.65"))
        assertNull(sharedRouteLink(null))
    }
}
