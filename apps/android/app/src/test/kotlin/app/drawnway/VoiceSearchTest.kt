package app.drawnway

import android.speech.SpeechRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSearchTest {
    private val listening = VoiceSearchState.Idle.after(VoiceSearchEvent.Started)

    @Test
    fun whatIsHeardEndsListening() {
        assertEquals(VoiceSearchState.Listening, listening)
        assertEquals(VoiceSearchState.Idle, listening.after(VoiceSearchEvent.Heard("Louvre")))
        assertEquals(VoiceSearchState.NoMatch, listening.after(VoiceSearchEvent.Heard(null)))
    }

    @Test
    fun errorsAreToldApart() {
        val after = { code: Int -> listening.after(VoiceSearchEvent.Error(code)) }

        assertEquals(VoiceSearchState.NoMatch, after(SpeechRecognizer.ERROR_SPEECH_TIMEOUT))
        assertEquals(VoiceSearchState.Denied, after(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS))
        assertEquals(VoiceSearchState.NoLanguage, after(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE))
        assertEquals(VoiceSearchState.Failed, after(SpeechRecognizer.ERROR_AUDIO))
    }

    @Test
    fun whatArrivesAfterAStopIsDropped() {
        val stopped = listening.after(VoiceSearchEvent.Stopped)

        assertEquals(VoiceSearchState.Idle, stopped)
        assertEquals(stopped, stopped.after(VoiceSearchEvent.Error(SpeechRecognizer.ERROR_CLIENT)))
        assertEquals(VoiceSearchState.Denied, stopped.after(VoiceSearchEvent.Refused))
    }

    @Test
    fun theFirstTextThatFitsIsTaken() {
        assertEquals("Louvre", heardText(listOf(" ", " Louvre ")))
        assertNull(heardText(listOf("a".repeat(MAX_PLACE_TEXT + 1))))
        assertNull(heardText(null))
    }

    @Test
    fun aLanguageIsFoundWhateverTheRegion() {
        assertTrue(hearsLanguage("pt-BR", listOf("en-US", "pt-PT")))
        assertTrue(hearsLanguage("zh-CN", listOf("cmn-Hans-CN")))
        assertFalse(hearsLanguage("es-ES", listOf("en-US")))
    }
}
