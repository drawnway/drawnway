package app.drawnway

import app.drawnway.core.AlertSound
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadAlertTest {
    @Test
    fun theOneSwitchStopsEveryKindAndKeepsWhatEachWasOn() {
        val chosen = Preferences(bumpAlerts = false, roadAlerts = false)
        val inForce = chosen.alertsInForce()
        for (alert in RoadAlert.entries) assertFalse(alert.name, alert.wanted(inForce))
        val again = chosen.copy(roadAlerts = true).alertsInForce()
        assertFalse(again.bumpAlerts)
        assertTrue(again.cameraAlerts)
    }

    @Test
    fun whatIsKeptQuietIsStoredAndReadBack() {
        val chosen = Preferences(tollPricesSaid = true).withSound(AlertSound.TOLLS, false).withSound(AlertSound.CAMERAS, false)
        val read = Preferences().withAssist(chosen.assistValues() + ("quiet_alerts" to "TOLLS,CAMERAS,SIRENS"), Preferences())
        assertEquals(setOf(AlertSound.TOLLS, AlertSound.CAMERAS), read.quietAlerts)
        assertTrue(read.tollPricesSaid)
        assertEquals(setOf(AlertSound.CAMERAS), read.withSound(AlertSound.TOLLS, true).quietAlerts)
    }

    @Test
    fun everyKindOfSoundHasASwitch() {
        assertEquals(AlertSound.entries.toSet(), RoadAlert.entries.mapTo(HashSet()) { it.sound })
    }
}
