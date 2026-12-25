package app.drawnway.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HowToTest {
    private val said = mapOf(HowTo.Large to "Dirigir caminhão ou motorhome", HowTo.Offline to "Dirigir sem internet")

    private fun find(query: String) = HowTo.entries.about(query) { said[it].orEmpty() }

    @Test
    fun aSubjectIsFoundByItsWordsInAnyOrderAndWithNoAccents() {
        assertEquals(listOf(HowTo.Large), find("CAMINHAO"))
        assertEquals(listOf(HowTo.Offline), find(" internet  dirigir "))
        assertEquals(listOf(HowTo.Large, HowTo.Offline).toSet(), find("dirigir").toSet())
        assertTrue(find("balsa").isEmpty())
    }

    @Test
    fun withNothingTypedEverySubjectIsThere() {
        assertEquals(HowTo.entries, find("  "))
    }

    @Test
    fun aPageShowsOnlyWhatIsSetInItAndEveryGroupHasASubject() {
        assertEquals(listOf(HowTo.Electric, HowTo.Large, HowTo.Tracker, HowTo.Plate), howTosOf(SettingsPage.Vehicle))
        assertTrue(howTosOf(SettingsPage.General).isEmpty())
        assertEquals(HowTo.entries, howTosOf(null))
        assertEquals(HowToGroup.entries.toSet(), HowTo.entries.map { it.group }.toSet())
    }
}
