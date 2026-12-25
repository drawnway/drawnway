package app.drawnway

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class FolderCopiesTest {
    private fun copy(
        day: Int,
        sealed: Boolean = false,
    ) = copyName(LocalDateTime.of(2026, 1, day, 10, 0), sealed)

    @Test
    fun theFiveNewestCopiesStay() {
        val names = (1..7).map { copy(it, sealed = it % 2 == 0) }
        assertEquals(listOf(copy(2, sealed = true), copy(1)), copiesToDrop(names.shuffled(), names.toSet(), copy(7)))
    }

    @Test
    fun filesTheAppDidNotWriteAreNeverDropped() {
        val others = listOf("drawnway-backup.zip", "drawnway-copy-20200101-000000 (1).zip", "my-drawnway-copy-20200101-000000.zip", "a.txt")
        val ours = (1..5).map { copy(it) }
        assertTrue(copiesToDrop(others + ours, ours.toSet() + others, copy(5)).isEmpty())
    }

    @Test
    fun theCopyJustWrittenStaysWhenTheClockWentBack() {
        val names = (2..6).map(::copy) + copy(1)
        assertEquals(listOf(copy(2)), copiesToDrop(names, names.toSet(), copy(1)))
    }

    @Test
    fun theCopiesOfAnotherPhoneOrOfBeforeAReinstallAreNeverDropped() {
        val theirs = (1..6).map { copy(it) }
        assertEquals(emptyList<String>(), copiesToDrop(theirs + copy(7), emptySet(), copy(7)))
    }

    @Test
    fun aCopyTellsWhenItWasMadeAndAnotherFileDoesNot() {
        val at = LocalDateTime.of(2026, 1, 3, 10, 0)
        assertEquals(at, copyMadeAt(copyName(at, sealed = false)))
        assertEquals(at, copyMadeAt(copyName(at, sealed = true)))
        assertEquals(null, copyMadeAt("drawnway-backup.zip"))
        assertEquals(null, copyMadeAt(copyName(at, sealed = false).replace("20260103", "20261399")))
    }
}
