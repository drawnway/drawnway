package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreferenceRestoreTest {
    @Test
    fun roadMarksAndAlertsTurnedOffStayOffWhenAnOlderBackupSaysNothingOfThem() {
        val off = Preferences(roadMarks = false, cameraAlerts = false, redLightAlerts = false, zoneAlerts = false)
        val restored = preferencesOf(emptyMap(), kept = off)
        assertFalse(restored.roadMarks)
        assertFalse(restored.cameraAlerts)
        assertFalse(restored.redLightAlerts)
        assertFalse(restored.zoneAlerts)
    }

    @Test
    fun aBackupFromBeforeAChoiceExistedLeavesItAsTheDriverHasIt() {
        val off = Preferences(overLockScreen = false)
        assertFalse(preferencesOf(emptyMap(), kept = off).overLockScreen)
        assertTrue(preferencesOf(emptyMap()).overLockScreen)
    }

    @Test
    fun theSmallWindowTurnedOffInAnOlderBackupIsTurnedOffAndOnSaysNothing() {
        val on = Preferences(floatingWindow = true)
        assertFalse(preferencesOf(mapOf("floating_window" to "false"), kept = on).floatingWindow)
        assertTrue(preferencesOf(mapOf("floating_window" to "true"), kept = on).floatingWindow)
        assertFalse(preferencesOf(mapOf("floating_window" to "true"), kept = Preferences(floatingWindow = false)).floatingWindow)
        assertTrue(preferencesOf(mapOf("floating_window" to "false", "small_window" to "true")).floatingWindow)
    }

    @Test
    fun aBackupThatHoldsTheChoiceDecidesIt() {
        val off = Preferences(overLockScreen = false)
        assertTrue(preferencesOf(mapOf("over_lock_screen" to "true"), kept = off).overLockScreen)
        assertFalse(preferencesOf(mapOf("over_lock_screen" to "false")).overLockScreen)
    }

    @Test
    fun breaksAndRaisedBuildingsFromBeforeTheyExistedStayAsTheDriverHasThem() {
        val chosen = Preferences(breakAfterMin = null, buildings = true)
        val restored = preferencesOf(emptyMap(), kept = chosen)
        assertNull(restored.breakAfterMin)
        assertTrue(restored.buildings)
        // A backup that holds them decides them.
        val held = preferencesOf(mapOf("break_after_min" to "180", "buildings_3d" to "false"), kept = chosen)
        assertEquals(180, held.breakAfterMin)
        assertFalse(held.buildings)
    }

    @Test
    fun theRoadLimitSignIsOnByDefaultAndAnOlderBackupLeavesItAlone() {
        assertTrue(Preferences().roadLimits && Preferences().roadLimitEstimates)
        val off = Preferences(roadLimits = false, roadLimitEstimates = false)
        assertEquals(off, preferencesOf(off.toValues()))
        assertFalse(preferencesOf(emptyMap(), kept = off).roadLimits)
        assertFalse(preferencesOf(emptyMap(), kept = off).roadLimitEstimates)
    }

    @Test
    fun bumpAndCrossingWarningsAreOnByDefaultKeptAndLeftAloneByAnOlderBackup() {
        assertTrue(Preferences().bumpAlerts && Preferences().crossingAlerts)
        val off = Preferences(bumpAlerts = false, crossingAlerts = false)
        assertEquals(off, preferencesOf(off.toValues()))
        assertFalse(preferencesOf(emptyMap(), kept = off).bumpAlerts)
        assertFalse(preferencesOf(emptyMap(), kept = off).crossingAlerts)
        assertTrue(preferencesOf(mapOf("bump_alerts" to "true"), kept = off).bumpAlerts)
        assertTrue(preferencesOf(mapOf("crossing_alerts" to "true"), kept = off).crossingAlerts)
    }

    @Test
    fun theRoadNameIsOnByDefaultAndKeptOff() {
        assertTrue(Preferences().roadName)
        val off = Preferences(roadName = false)
        assertEquals(off, preferencesOf(off.toValues()))
        assertFalse(preferencesOf(emptyMap(), kept = off).roadName)
    }

    @Test
    fun theRoughSurfaceWarningIsOnByDefaultKeptAndLeftAloneByAnOlderBackup() {
        assertTrue(Preferences().roughAlerts)
        val off = Preferences(roughAlerts = false)
        assertEquals(off, preferencesOf(off.toValues()))
        assertFalse(preferencesOf(emptyMap(), kept = off).roughAlerts)
        assertTrue(preferencesOf(mapOf("rough_alerts" to "true"), kept = off).roughAlerts)
    }

    @Test
    fun theClosedRoadWarningIsOnByDefaultAndKept() {
        assertTrue(preferencesOf(emptyMap()).closedAlerts)
        val off = Preferences(closedAlerts = false)
        assertEquals(off, preferencesOf(off.toValues()))
    }

    @Test
    fun placesThatFloodAreToldOfAndAvoidedByDefaultAndEachSwitchIsKept() {
        assertTrue(preferencesOf(emptyMap()).floodAlerts)
        assertTrue(preferencesOf(emptyMap()).avoidFloods)
        for (off in listOf(Preferences(floodAlerts = false), Preferences(avoidFloods = false))) {
            assertEquals(off, preferencesOf(off.toValues()))
        }
    }

    @Test
    fun whoTurnedTheLimitSignOffBeforeTheRoughWarningExistedIsNotAskedAboutTheRoadsAgain() {
        assertFalse(preferencesOf(mapOf("road_limits" to "false")).roughAlerts)
        assertTrue(preferencesOf(mapOf("road_limits" to "true")).roughAlerts)
        assertTrue(preferencesOf(mapOf("road_limits" to "false", "rough_alerts" to "true")).roughAlerts)
    }

    @Test
    fun everyChoiceWrittenIsOneTheStoreKeeps() {
        // A key left out of the list is written nowhere: the choice is gone with the app closed.
        // Some keys are written only once their choice is made, so each of those is made here.
        val chosen =
            Preferences(
                language = AppLanguage.Spanish,
                units = UnitSystem.Imperial,
                profileName = "A",
                voiceName = "v",
                plate = "ABC1D23",
                speedAlertKph = 50,
                largeVehicle = LargeVehicle(on = true, measures = VehicleMeasure.entries.associateWith { 3.0 }),
            )
        assertEquals(emptySet<String>(), chosen.toValues().keys - PREFERENCE_KEYS.toSet())
    }

    @Test
    fun theFlatMapIsKeptAndABackupFromBeforeItLeavesTheChoiceAlone() {
        assertFalse(Preferences().flatMap)
        val flat = Preferences(flatMap = true)
        assertTrue(preferencesOf(flat.toValues()).flatMap)
        assertTrue(preferencesOf(emptyMap(), kept = flat).flatMap)
        assertFalse(preferencesOf(mapOf("flat_map" to "false"), kept = flat).flatMap)
        val clear = Preferences(clearColors = true)
        assertTrue(preferencesOf(clear.toValues()).clearColors)
        assertTrue(preferencesOf(emptyMap(), kept = clear).clearColors)
    }

    @Test
    fun aBackupFromBeforeVoicesAndDecorationsLeavesThemAndANewerOneDecidesThem() {
        val chosen = Preferences(voiceName = "pt-br-x-afs-local", decoration = VehicleTheme.Holidays)
        val older = preferencesOf(emptyMap(), kept = chosen)
        assertEquals("pt-br-x-afs-local", older.voiceName)
        assertEquals(VehicleTheme.Holidays, older.decoration)
        // The voice of the system is written down too, so it is told from no choice at all.
        val reset = preferencesOf(Preferences().toValues(), kept = chosen)
        assertNull(reset.voiceName)
        assertEquals(VehicleTheme.None, reset.decoration)
        assertEquals(chosen, preferencesOf(chosen.toValues()))
    }

    @Test
    fun theWarningOfTheSignsIsOnUntilTurnedOff() {
        assertTrue(Preferences().warnsOfSpeed)
        // The sound of going over the limit was on for all before: only one asked for now plays.
        assertFalse(preferencesOf(mapOf("speed_sound" to "true")).speedSound)
        assertTrue(preferencesOf(Preferences(speedSound = true).toValues()).speedSound)
        val off = Preferences(signWarning = false)
        assertFalse(off.warnsOfSpeed)
        assertFalse(preferencesOf(off.toValues()).signWarning)
        assertTrue(off.copy(speedAlertKph = 80).warnsOfSpeed)
    }
}
