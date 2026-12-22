package app.drawnway.nav

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.MediaPlayer
import android.os.Build
import android.util.Log
import java.io.File
import java.io.IOException

private const val TAG = "ClipSequence"

/** How a sentence is to sound. [device] is null to play where the system sends it. */
internal class ClipOutput(
    val volume: Float,
    val device: AudioDeviceInfo?,
    /** The device was asked for and the player would not take it. */
    val onRefused: () -> Unit,
)

/**
 * Plays the clips of one sentence, one after the other. Audio focus, the timeout and who is told
 * of the end belong to [Speaker].
 *
 * MediaPlayer because it reads both formats of a pack from Android 8, says when a clip ends and
 * can be sent to the phone speaker. SoundPool does not report the end of a sound, and AudioTrack
 * would need the OGG files decoded by hand. Every player is made ready before the first one
 * starts, so the pause between clips is short and a broken file is found before any sound.
 */
internal class ClipSequence(
    private val attributes: AudioAttributes,
) {
    private class Sentence(
        val owner: String,
        val players: List<MediaPlayer>,
    )

    private val lock = Any()

    /** The sentence being played. Guarded by [lock]. */
    private var current: Sentence? = null

    /**
     * Starts the clips of [owner] in place of what was playing. False when one could not be made
     * ready, with nothing playing. [onEnd] is told once, unless the sentence is stopped.
     */
    fun start(
        owner: String,
        files: List<File>,
        output: ClipOutput,
        onEnd: (succeeded: Boolean) -> Unit,
    ): Boolean {
        stop()
        val players = ArrayList<MediaPlayer>(files.size)
        return try {
            files.forEach { players.add(prepared(it, output)) }
            val sentence = Sentence(owner, players)
            synchronized(lock) {
                current = sentence
                listen(sentence, onEnd)
                sentence.players.first().start()
            }
            true
        } catch (e: IOException) {
            failed(players, e)
        } catch (e: IllegalStateException) {
            failed(players, e)
        }
    }

    /** Stops the sentence being played. */
    fun stop() {
        synchronized(lock) { take() }?.let(::release)
    }

    /** Stops the sentence of [owner] when it is the one playing. False when it is not. */
    fun stop(owner: String): Boolean {
        val sentence = synchronized(lock) { if (current?.owner == owner) take() else null }
        sentence?.let(::release)
        return sentence != null
    }

    /** Called with [lock] held. */
    private fun take(): Sentence? = current.also { current = null }

    private fun release(sentence: Sentence) = sentence.players.forEach(MediaPlayer::release)

    private fun prepared(
        file: File,
        output: ClipOutput,
    ): MediaPlayer {
        val player = MediaPlayer()
        try {
            player.setAudioAttributes(attributes)
            player.setVolume(output.volume, output.volume)
            player.setDataSource(file.path)
            val device = output.device
            if (device != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && !player.setPreferredDevice(device)) {
                output.onRefused()
            }
            player.prepare()
        } catch (e: IOException) {
            player.release()
            throw e
        } catch (e: IllegalStateException) {
            player.release()
            throw e
        }
        return player
    }

    private fun listen(
        sentence: Sentence,
        onEnd: (Boolean) -> Unit,
    ) {
        sentence.players.forEachIndexed { index, player ->
            val next = sentence.players.getOrNull(index + 1)
            player.setOnCompletionListener {
                if (next == null) end(sentence, true, onEnd) else follow(sentence, next, onEnd)
            }
            player.setOnErrorListener { _, _, _ ->
                end(sentence, false, onEnd)
                true
            }
        }
    }

    private fun follow(
        sentence: Sentence,
        next: MediaPlayer,
        onEnd: (Boolean) -> Unit,
    ) {
        // Checked and started in one step, so a released player is never started.
        val started = synchronized(lock) { current !== sentence || runCatching { next.start() }.isSuccess }
        if (!started) end(sentence, false, onEnd)
    }

    private fun end(
        sentence: Sentence,
        succeeded: Boolean,
        onEnd: (Boolean) -> Unit,
    ) {
        val ended = synchronized(lock) { if (current === sentence) take() else null } ?: return
        release(ended)
        onEnd(succeeded)
    }

    private fun failed(
        players: List<MediaPlayer>,
        cause: Exception,
    ): Boolean {
        Log.w(TAG, "A recorded clip could not be played (${cause.javaClass.simpleName})")
        synchronized(lock) { take() }
        players.forEach(MediaPlayer::release)
        return false
    }
}
