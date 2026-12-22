package app.drawnway.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShortNameTest {
    @Test
    fun aNameIsTrimmedAndAnEmptyOneIsNoName() {
        assertEquals("Ana", shortName("  Ana "))
        assertNull(shortName("   "))
    }

    @Test
    fun aLongNameIsCutWithoutSplittingACharacterInTwo() {
        assertEquals(40, shortName("a".repeat(50))?.length)
        // The car emoji takes two code units, and the cut would fall between them.
        val cut = shortName("a".repeat(39) + "\ud83d\ude97" + "b")
        assertEquals("a".repeat(39), cut)
    }
}
