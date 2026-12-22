package app.drawnway.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class VoiceToneTest {
    private val rate = 22_050

    /** A voiced sound: a tone with overtones, as a vowel is. */
    private fun vowel(hz: Double): ShortArray =
        ShortArray(rate) { index ->
            val turn = 2 * PI * hz * index / rate
            (8_000 * (sin(turn) + 0.5 * sin(2 * turn) + 0.25 * sin(3 * turn))).toInt().toShort()
        }

    @Test
    fun aLowVoiceAndAHighVoiceAreToldApart() {
        assertEquals(120.0, pitchHz(vowel(120.0), rate)!!, 4.0)
        assertEquals(215.0, pitchHz(vowel(215.0), rate)!!, 6.0)
        assertEquals(VoiceTone.Low, toneOf(vowel(120.0), rate))
        assertEquals(VoiceTone.High, toneOf(vowel(215.0), rate))
    }

    @Test
    fun silenceAndTooShortASoundHaveNoPitch() {
        assertNull(toneOf(ShortArray(rate), rate))
        assertNull(toneOf(vowel(120.0).copyOf(1_000), rate))
    }

    @Test
    fun aWaveFileIsReadWithItsRateAndAnythingElseIsRefused() {
        val file = ByteArray(44 + 4)
        // The whole header an engine writes: the sizes, the format chunk and the data chunk.
        "RIFF".encodeToByteArray().copyInto(file, 0)
        file[4] = 40
        "WAVE".encodeToByteArray().copyInto(file, 8)
        "fmt ".encodeToByteArray().copyInto(file, 12)
        file[16] = 16
        file[20] = 1
        file[22] = 1
        file[28] = 0x44
        file[29] = 0xAC.toByte()
        file[32] = 2
        file[34] = 16
        "data".encodeToByteArray().copyInto(file, 36)
        file[40] = 4
        file[24] = 0x22
        file[25] = 0x56
        file[44] = 0x34
        file[45] = 0x12
        file[46] = 0xFF.toByte()
        file[47] = 0xFF.toByte()
        val wave = readWave(file)!!
        assertEquals(22_050, wave.rate)
        assertEquals(listOf<Short>(0x1234, -1), wave.samples.toList())
        assertNull(readWave(ByteArray(10)))
        // Two channels read as one would halve the pitch heard.
        assertNull(readWave(file.copyOf().also { it[22] = 2 }))
        assertNull(readWave(file.copyOf().also { it[34] = 8 }))
        assertNull(readWave(file.copyOf().also { it[0] = 0 }))
    }
}
