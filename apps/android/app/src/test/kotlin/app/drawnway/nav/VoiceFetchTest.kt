package app.drawnway.nav

import android.speech.tts.TextToSpeech
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceFetchTest {
    @Test
    fun aVoiceTheEngineHasButDidNotInstallIsWaitedFor() {
        assertEquals(VoiceNeed.Download, voiceNeed(TextToSpeech.LANG_MISSING_DATA, notInstalled = true))
        // Some engines answer that the language is there and mark the voice instead.
        assertEquals(VoiceNeed.Download, voiceNeed(TextToSpeech.LANG_COUNTRY_AVAILABLE, notInstalled = true))
    }

    @Test
    fun aLanguageTheEngineDoesNotSpeakIsNotWaitedFor() {
        assertEquals(VoiceNeed.Unsupported, voiceNeed(TextToSpeech.LANG_NOT_SUPPORTED, notInstalled = false))
        assertEquals(VoiceNeed.Unsupported, voiceNeed(TextToSpeech.LANG_NOT_SUPPORTED, notInstalled = true))
    }

    @Test
    fun missingDataTheEngineIsNotFetchingIsNotCalledADownload() {
        assertEquals(VoiceNeed.Install, voiceNeed(TextToSpeech.LANG_MISSING_DATA, notInstalled = false))
    }

    @Test
    fun anInstalledVoiceNeedsNothing() {
        assertEquals(VoiceNeed.Ready, voiceNeed(TextToSpeech.LANG_AVAILABLE, notInstalled = false))
        assertEquals(VoiceNeed.Ready, voiceNeed(TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE, notInstalled = false))
    }
}
