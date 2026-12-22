package app.drawnway

import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceWatchTest {
    private val state = MutableStateFlow(UiState())

    @Test
    fun aPromptHeardInTheLanguageBeforeSaysNothingOfTheOneChosenNow() {
        val voice = VoiceWatch(state, "en-US")
        assertTrue(voice.speak("es-ES"))
        voice.report("es-ES", missing = true)
        // The English prompt that was still playing ends now.
        voice.report("en-US", missing = false)
        assertTrue(state.value.voiceMissing)
    }

    @Test
    fun aFailureInTheLanguageBeforeDoesNotMarkTheOneChosenNow() {
        val voice = VoiceWatch(state, "en-US")
        voice.speak("pt-BR")
        voice.report("en-US", missing = true)
        assertFalse(state.value.voiceMissing)
    }

    @Test
    fun theDeviceRegionDoesNotHideAReportOfTheLanguageSpoken() {
        // The device says British English and the core speaks its English, tagged en-US.
        val voice = VoiceWatch(state, "en-GB")
        voice.report("en-US", missing = true)
        assertTrue(state.value.voiceMissing)
        voice.report("en-US", missing = false)
        assertFalse(state.value.voiceMissing)
    }

    @Test
    fun aNewLanguageStartsWithNoVoiceKnownMissing() {
        val voice = VoiceWatch(state, "en-US")
        voice.report("en-US", missing = true)
        assertFalse(voice.speak("en-US"))
        assertTrue(state.value.voiceMissing)
        assertTrue(voice.speak("zh-CN"))
        assertFalse(state.value.voiceMissing)
    }
}
