package app.drawnway.ui

import app.drawnway.Note
import app.drawnway.Problem
import app.drawnway.R
import app.drawnway.UiState
import org.junit.Assert.assertEquals
import org.junit.Test

class PartNewsTest {
    @Test
    fun `the menu tells how the download goes and what came of it`() {
        assertEquals(PartNews(share = 0.4f), UiState(mapDownload = 0.4f).partNews())
        assertEquals(PartNews(words = R.string.map_saved), UiState(note = Note.MapSaved).partNews())
        val far = UiState(problem = Problem.MapTooLarge).partNews()
        assertEquals(PartNews(words = R.string.error_map_too_large, failed = true), far)
    }

    @Test
    fun `what has nothing to do with maps is not told there`() {
        assertEquals(PartNews(), UiState(problem = Problem.NoGps, note = Note.BackupSaved).partNews())
    }

    @Test
    fun `a download asked for shows beside the notice of a weak signal`() {
        val ranks = listOf(MapRank.Gps, MapRank.Asked, MapRank.Nearby)
        assertEquals(setOf(0, 1, 2), fitting(listOf(50, 50, 50), ranks, room = 400, gap = 10))
    }
}
