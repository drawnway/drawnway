package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocationIssueTest {
    @Test
    fun aFirstRefusalMayStillBeRetriedAndARepeatedRefusalMaySuppressThePrompt() {
        assertEquals(LocationDenial.Retryable, LocationDenial.None.reconcile(precise = false, showsRationale = false, refused = true))
        assertEquals(LocationDenial.Retryable, LocationDenial.Retryable.reconcile(precise = false, showsRationale = true, refused = true))
        assertEquals(LocationDenial.Blocked, LocationDenial.Retryable.reconcile(precise = false, showsRationale = false, refused = true))
    }

    @Test
    fun relaunchOrCanceledRequestPreservesKnownHistoryWithoutCountingAnotherRefusal() {
        for (previous in LocationDenial.entries) {
            assertEquals(previous, previous.reconcile(precise = false, showsRationale = false))
        }
    }

    @Test
    fun aGrantClearsTheHistoryAndARenewedRationaleAllowsAnotherRequest() {
        assertEquals(LocationDenial.None, LocationDenial.Blocked.reconcile(precise = true, showsRationale = false))
        assertEquals(LocationDenial.Retryable, LocationDenial.Blocked.reconcile(precise = false, showsRationale = true))
    }

    @Test
    fun disabledLocationTakesPriorityOverPermissions() {
        assertEquals(LocationIssue.Disabled, locationIssue(enabled = false, precise = true, approximate = true, blocked = false))
    }

    @Test
    fun approximateAccessHasItsOwnRecoveryEvenAfterARefusedUpgrade() {
        assertEquals(LocationIssue.Approximate, locationIssue(enabled = true, precise = false, approximate = true, blocked = true))
    }

    @Test
    fun blockedLocationNeedsSettingsWhileAFirstRequestDoesNot() {
        assertEquals(LocationIssue.Blocked, locationIssue(enabled = true, precise = false, approximate = false, blocked = true))
        assertNull(locationIssue(enabled = true, precise = false, approximate = false, blocked = false))
    }

    @Test
    fun grantingPrecisionInSettingsOverridesPreviousDenial() {
        assertNull(locationIssue(enabled = true, precise = true, approximate = true, blocked = true))
    }
}
