package app.drawnway.nav

import kotlin.math.sqrt

/** How a voice sounds: the pitch of a man's voice or of a woman's. */
enum class VoiceTone { Low, High }

/** Speech in plain samples. */
internal class Wave(
    val samples: ShortArray,
    val rate: Int,
)

private const val WAVE_HEADER = 44
private const val RATE_AT = 24
private const val BYTE = 0xFF
private const val BITS = 8

/** The pitch of speech lies between these. */
private const val LOWEST_HZ = 70
private const val HIGHEST_HZ = 400

/** Below this a voice is heard as low. Men speak around 120 Hz and women around 210 Hz. */
private const val LOW_BELOW_HZ = 165.0
private const val FRAME_MS = 40
private const val MS_PER_SECOND = 1_000

/** A frame quieter than this share of full scale is a pause, and one less regular than [VOICED] is a consonant. */
private const val QUIET = 0.02
private const val VOICED = 0.5
private const val FULL_SCALE = 32_768.0
private const val FRAMES_NEEDED = 5
private const val NEAR_BEST = 0.95

/** Reads a 16 bit mono wave file, as speech engines write. Null when it is not one. */
internal fun readWave(bytes: ByteArray): Wave? {
    if (bytes.size <= WAVE_HEADER) return null
    val rate = (0 until Int.SIZE_BYTES).sumOf { (bytes[RATE_AT + it].toInt() and BYTE) shl (BITS * it) }
    if (rate <= 0) return null
    val samples =
        ShortArray((bytes.size - WAVE_HEADER) / 2) { index ->
            val at = WAVE_HEADER + index * 2
            ((bytes[at].toInt() and BYTE) or (bytes[at + 1].toInt() shl BITS)).toShort()
        }
    return Wave(samples, rate)
}

/** Whether the speech in [samples] is in a low voice or a high one. Null when no pitch is heard in it. */
internal fun toneOf(
    samples: ShortArray,
    rate: Int,
): VoiceTone? = pitchHz(samples, rate)?.let { if (it < LOW_BELOW_HZ) VoiceTone.Low else VoiceTone.High }

/** The pitch of the speech in [samples]: the middle one of its voiced stretches. */
internal fun pitchHz(
    samples: ShortArray,
    rate: Int,
): Double? {
    val frame = rate * FRAME_MS / MS_PER_SECOND
    val shortest = rate / HIGHEST_HZ
    val longest = rate / LOWEST_HZ
    if (shortest < 1 || frame <= longest) return null
    val pitches = ArrayList<Double>()
    var start = 0
    while (start + frame + longest <= samples.size) {
        periodOf(samples, start, frame, shortest..longest)?.let { pitches += rate.toDouble() / it }
        start += frame
    }
    if (pitches.size < FRAMES_NEEDED) return null
    pitches.sort()
    return pitches[pitches.size / 2]
}

/** How many samples the sound in a frame takes to repeat, when it is loud and regular enough to tell. */
private fun periodOf(
    samples: ShortArray,
    start: Int,
    frame: Int,
    lags: IntRange,
): Int? {
    var energy = 0.0
    for (index in start until start + frame) energy += samples[index].toDouble() * samples[index]
    val loud = sqrt(energy / frame) >= QUIET * FULL_SCALE
    return if (loud) repeatOf(samples, start, frame, lags, energy) else null
}

private fun repeatOf(
    samples: ShortArray,
    start: Int,
    frame: Int,
    lags: IntRange,
    energy: Double,
): Int? {
    val likeness =
        DoubleArray(lags.last - lags.first + 1) { step ->
            val lag = lags.first + step
            var match = 0.0
            var shifted = 0.0
            for (index in start until start + frame) {
                match += samples[index].toDouble() * samples[index + lag]
                shifted += samples[index + lag].toDouble() * samples[index + lag]
            }
            if (shifted > 0.0) match / sqrt(energy * shifted) else 0.0
        }
    val best = likeness.max()
    if (best < VOICED) return null
    // A sound that repeats every period repeats every two periods as well: the shortest wins.
    var at = likeness.indexOfFirst { it >= best * NEAR_BEST }
    // From the foot of that peak up to its top.
    while (at + 1 < likeness.size && likeness[at + 1] > likeness[at]) at++
    return lags.first + at
}
