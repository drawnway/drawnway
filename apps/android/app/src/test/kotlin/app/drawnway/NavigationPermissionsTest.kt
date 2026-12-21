package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NavigationPermissionsTest {
    @Test
    fun missingPreciseLocationTakesPriorityEvenWhenNotificationsAreOptional() {
        for (offer in listOf(true, false)) {
            assertEquals(NavigationPermission.Location, nextPermission(preciseLocation = false, offerNotifications = offer))
        }
    }

    @Test
    fun notificationOfferFollowsPreciseLocation() {
        assertEquals(NavigationPermission.Notifications, nextPermission(preciseLocation = true, offerNotifications = true))
    }

    @Test
    fun noFurtherPromptWhenNotificationOfferWasHandledOrDoesNotApply() {
        assertNull(nextPermission(preciseLocation = true, offerNotifications = false))
    }
}
