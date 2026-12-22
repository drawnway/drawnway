package app.drawnway.ui

import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.view.KeyEvent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.drawnway.R

/** What is known, during this trip, of music played by another app. */
internal enum class Music {
    /** None was heard: there is nothing the buttons would act on. */
    Absent,
    Playing,

    /** It played and stopped. The buttons stay, so that it can be taken up again. */
    Held,
    ;

    fun after(playing: Boolean): Music =
        when {
            playing -> Playing
            this == Absent -> Absent
            else -> Held
        }
}

/** What players of music, podcasts and radio say they play. The voice of the trip says guidance. */
private val MUSIC_USAGES = setOf(AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_UNKNOWN, AudioAttributes.USAGE_GAME)

private fun List<AudioPlaybackConfiguration>.hasMusic(): Boolean = any { it.audioAttributes.usage in MUSIC_USAGES }

/** Presses a media key, which the system hands to the player in use. */
private fun AudioManager.press(key: Int) {
    dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
    dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
}

/** Follows whether another app plays music, for as long as the trip screen is shown. */
@Composable
private fun rememberMusic(audio: AudioManager): Music {
    // Kept while the trip is in its small window, so music paused there can be taken up after.
    var music by rememberSaveable { mutableStateOf(Music.Absent) }
    DisposableEffect(audio) {
        val callback =
            object : AudioManager.AudioPlaybackCallback() {
                override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
                    music = music.after(configs.hasMusic())
                }
            }
        // With no handler the answers come on the main thread, where the state is read.
        audio.registerAudioPlaybackCallback(callback, null)
        music = music.after(audio.activePlaybackConfigurations.hasMusic())
        onDispose { audio.unregisterAudioPlaybackCallback(callback) }
    }
    return music
}

/**
 * Pause, continue and next for the music another app plays, so the driver does not leave the
 * trip to reach them. Shown once music is heard on this trip, and not before.
 */
@Composable
internal fun MediaRow(wanted: Boolean) {
    // Turned off, other apps are not even listened for.
    if (!wanted) return
    val context = LocalContext.current
    val audio = remember(context) { context.getSystemService(AudioManager::class.java) } ?: return
    val music = rememberMusic(audio)
    if (music == Music.Absent) return
    val playing = music == Music.Playing
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), modifier = Modifier.fillMaxWidth()) {
        FilledTonalIconButton(
            onClick = { audio.press(if (playing) KeyEvent.KEYCODE_MEDIA_PAUSE else KeyEvent.KEYCODE_MEDIA_PLAY) },
            modifier = Modifier.size(56.dp),
        ) {
            Icon(
                painterResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play),
                contentDescription = stringResource(if (playing) R.string.music_pause else R.string.music_play),
            )
        }
        FilledTonalIconButton(onClick = { audio.press(KeyEvent.KEYCODE_MEDIA_NEXT) }, modifier = Modifier.size(56.dp)) {
            Icon(painterResource(R.drawable.ic_next), contentDescription = stringResource(R.string.music_next))
        }
    }
}
