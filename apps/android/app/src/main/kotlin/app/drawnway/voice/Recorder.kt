package app.drawnway.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val TAG = "Recorder"

/** The one rate every Android device records at. */
internal const val RECORD_RATE = 44_100
private const val LONGEST_SECONDS = 6
private const val READS_PER_SECOND = 10

/** Records one clip from the microphone. */
internal class Recorder(
    private val context: Context,
) {
    /**
     * Records until [done] answers true or the longest clip is reached. Null when the
     * microphone is not allowed or cannot be used. Blocks: not for the main thread.
     */
    suspend fun record(done: () -> Boolean): ShortArray? {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return null
        return try {
            capture(done)
        } catch (e: SecurityException) {
            failed(e)
        } catch (e: IllegalArgumentException) {
            failed(e)
        } catch (e: IllegalStateException) {
            failed(e)
        }
    }

    // record() checks the permission, and a refusal that comes after is caught there.
    @SuppressLint("MissingPermission")
    private suspend fun capture(done: () -> Boolean): ShortArray? {
        val smallest = AudioRecord.getMinBufferSize(RECORD_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val chunk = ShortArray(RECORD_RATE / READS_PER_SECOND)
        val record =
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                RECORD_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(smallest, chunk.size * Short.SIZE_BYTES),
            )
        val samples = ShortArray(RECORD_RATE * LONGEST_SECONDS)
        var filled = 0
        try {
            if (record.state != AudioRecord.STATE_INITIALIZED) return null
            record.startRecording()
            while (filled < samples.size && !done()) {
                currentCoroutineContext().ensureActive()
                val read = record.read(chunk, 0, minOf(chunk.size, samples.size - filled))
                if (read <= 0) break
                chunk.copyInto(samples, filled, 0, read)
                filled += read
            }
        } finally {
            record.release()
        }
        return samples.copyOf(filled)
    }

    private fun failed(cause: Exception): ShortArray? {
        Log.w(TAG, "The microphone could not be used (${cause.javaClass.simpleName})")
        return null
    }
}
