package app.drawnway.ui

import androidx.annotation.StringRes
import app.drawnway.Note
import app.drawnway.R

/** The sentence the panel shows for something that just went well. */
@StringRes
internal fun noteText(note: Note): Int =
    when (note) {
        Note.MapSaved -> R.string.map_saved
        Note.MapKept -> R.string.map_kept
        Note.MapKeptPartly -> R.string.map_kept_partly
        Note.PlaceWaits -> R.string.place_waits
        Note.RouteWaits -> R.string.route_waits
        Note.NoPlaceToMark -> R.string.own_alert_no_place
        Note.ClosureKept -> R.string.closed_kept
        Note.ClosureAround -> R.string.closed_around
        Note.OnlyWay -> R.string.only_way
        Note.BackupSaved -> R.string.backup_saved
        Note.BackupSavedPartly -> R.string.backup_saved_partly
        Note.SpeakerRefused -> R.string.speaker_refused
        Note.BackupRestored -> R.string.backup_restored
        Note.BackupRestoredPartly -> R.string.backup_restored_partly
        Note.CloudCopyDeleted -> R.string.cloud_deleted
    }
