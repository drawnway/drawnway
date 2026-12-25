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
        assertEquals(listOf(copy(2, sealed = true), copy(1)), copiesToDrop(names.shuffled(), copy(7)))
    }

    @Test
    fun filesTheAppDidNotWriteAreNeverDropped() {
        val others = listOf("drawnway-backup.zip", "drawnway-copy-20200101-000000 (1).zip", "my-drawnway-copy-20200101-000000.zip", "a.txt")
        assertTrue(copiesToDrop(others + (1..5).map(::copy), copy(5)).isEmpty())
    }

    @Test
    fun theCopyJustWrittenStaysWhenTheClockWentBack() {
        val names = (2..6).map(::copy) + copy(1)
        assertEquals(listOf(copy(2)), copiesToDrop(names, copy(1)))
    }
}
