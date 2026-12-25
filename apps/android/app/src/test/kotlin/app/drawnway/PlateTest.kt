package app.drawnway

import app.drawnway.core.Point
import app.drawnway.core.RestrictedZone
import app.drawnway.core.Restrictions
import app.drawnway.core.UnknownZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlateTest {
    private val line = listOf(Point(0.0, 0.0), Point(0.0, 0.1))

    @Test
    fun aPlateIsKeptTrimmedAndUpperCased() {
        assertEquals("ABC1D23", cleanPlate("  abc1d23 "))
        assertEquals("AB-12 CD", cleanPlate("ab-12 cd"))
        assertEquals("ABC1D23", cleanPlate("abc.1d23!\n"))
        assertNull(cleanPlate("   "))
        assertNull(cleanPlate("..."))
    }

    @Test
    fun aPlateOfAnyScriptIsTakenWithDigitsTheCoreReads() {
        assertEquals("沪A123", cleanPlate("沪a１２３"))
        assertEquals("أب 45", cleanPlate("أب ٤٥"))
    }

    @Test
    fun aPlateIsNoLongerThanSixteen() {
        assertEquals("A".repeat(16), cleanPlate("a".repeat(30)))
        assertEquals("A".repeat(15), cleanPlate("a".repeat(15) + " b"))
        assertEquals(16, plateInput("1".repeat(30)).length)
    }

    @Test
    fun theFieldKeepsASpaceStillBeingTypedAfter() {
        assertEquals("ABC ", plateInput("abc "))
    }

    @Test
    fun thePlateAndItsSwitchComeBackFromTheStore() {
        val chosen = Preferences(plate = "ABC1D23", plateWarnings = false)

        assertEquals(chosen, preferencesOf(chosen.toValues()))
        assertNull(chosen.watchedPlate)
        assertEquals("ABC1D23", chosen.copy(plateWarnings = true).watchedPlate)
    }

    @Test
    fun aBackupThatSaysNothingOfAPlateLeavesIt() {
        val kept = Preferences(plate = "ABC1D23", plateWarnings = false)

        val restored = preferencesOf(Preferences().toValues() - "plate_warnings", kept = kept)

        assertEquals("ABC1D23", restored.plate)
        assertEquals(false, restored.plateWarnings)
    }

    @Test
    fun aPlateInAFileIsCleanedLikeATypedOne() {
        assertEquals("ABC1D23", preferencesOf(mapOf("plate" to " abc1d23\u0000")).plate)
    }

    @Test
    fun theZonesOfTheCoreBecomeTheRowsOfThePanel() {
        val zone = RestrictedZone("xx", "Test zone", 100.0, 1020u, 1200u, 0L, true, emptyList())

        val notice = plateNotice(line, Restrictions(listOf(zone), emptyList(), null))

        assertEquals(PlateNotice(line, listOf(PlateZone("xx", "Test zone", 1200, true)), outOfDate = false), notice)
    }

    @Test
    fun aZoneWithRulesRunOutIsSaidAndNothingElseIsNot() {
        val unknown = Restrictions(emptyList(), listOf(UnknownZone("xx", "Test zone", 100.0)), null)

        assertEquals(PlateNotice(line, emptyList(), outOfDate = true), plateNotice(line, unknown))
        assertNull(plateNotice(line, Restrictions(emptyList(), emptyList(), null)))
    }
}
