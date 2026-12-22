package app.drawnway.voice

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

private const val HEADER = 44
private const val FMT_BYTES = 16
private const val PLAIN = 1
private const val SAMPLE_BYTES = 2
private const val SAMPLE_BITS = 16
private const val RIFF_PREFIX = 8

/** Below this share of full scale a sample is the noise of the room. */
private const val SILENCE = 600

/** Kept around what is loud, so that a soft first or last sound is not cut off. */
private const val MARGIN_MS = 120
private const val MS_PER_SECOND = 1_000

/** The recording without the silence before and after. Empty when nothing was heard. */
internal fun trimSilence(
    samples: ShortArray,
    rate: Int,
): ShortArray {
    val first = samples.indexOfFirst { abs(it.toInt()) > SILENCE }
    if (first < 0) return ShortArray(0)
    val last = samples.indexOfLast { abs(it.toInt()) > SILENCE }
    val margin = rate * MARGIN_MS / MS_PER_SECOND
    return samples.copyOfRange((first - margin).coerceAtLeast(0), (last + margin + 1).coerceAtMost(samples.size))
}

/** A WAV file of 16 bit mono samples. */
internal fun waveBytes(
    samples: ShortArray,
    rate: Int,
): ByteArray {
    val data = samples.size * SAMPLE_BYTES
    val bytes = ByteBuffer.allocate(HEADER + data).order(ByteOrder.LITTLE_ENDIAN)
    bytes.put("RIFF".toByteArray()).putInt(HEADER - RIFF_PREFIX + data).put("WAVE".toByteArray())
    bytes.put("fmt ".toByteArray()).putInt(FMT_BYTES)
    bytes.putShort(PLAIN.toShort()).putShort(1)
    bytes.putInt(rate).putInt(rate * SAMPLE_BYTES)
    bytes.putShort(SAMPLE_BYTES.toShort()).putShort(SAMPLE_BITS.toShort())
    bytes.put("data".toByteArray()).putInt(data)
    bytes.asShortBuffer().put(samples)
    return bytes.array()
}
