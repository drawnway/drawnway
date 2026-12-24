package app.drawnway.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.drawnway.R
import app.drawnway.VoiceSearchEvent
import app.drawnway.VoiceSearchState
import app.drawnway.after
import app.drawnway.heardText
import app.drawnway.hearsLanguage

/**
 * The speech recognizer of the device, never one on a server. Made on first use and used from
 * the main thread only.
 */
internal class VoiceInput(
    create: () -> SpeechRecognizer,
    private val language: String,
    private val onHeard: (String) -> Unit,
) : RecognitionListener {
    private val made = lazy { create().also { it.setRecognitionListener(this) } }

    var state by mutableStateOf(VoiceSearchState.Idle)
        private set

    /** Whether the device is not known to lack the language. */
    var hears by mutableStateOf(true)
        private set

    fun start() {
        take(VoiceSearchEvent.Started)
        made.value.startListening(request())
    }

    fun stop() {
        if (state != VoiceSearchState.Listening) return
        made.value.cancel()
        take(VoiceSearchEvent.Stopped)
    }

    fun refused() = take(VoiceSearchEvent.Refused)

    /** Asks which languages are on the device. With no clear answer the button stays. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun checkLanguage(context: Context) {
        made.value.checkRecognitionSupport(
            request(),
            context.mainExecutor,
            object : RecognitionSupportCallback {
                override fun onSupportResult(recognitionSupport: RecognitionSupport) {
                    val installed = recognitionSupport.installedOnDeviceLanguages
                    val all = installed + recognitionSupport.supportedOnDeviceLanguages
                    if (all.isNotEmpty()) hears = hearsLanguage(language, installed)
                }

                override fun onError(error: Int) = Unit
            },
        )
    }

    fun release() {
        if (made.isInitialized()) made.value.destroy()
    }

    override fun onResults(results: Bundle?) {
        if (state != VoiceSearchState.Listening) return
        val text = heardText(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
        take(VoiceSearchEvent.Heard(text))
        text?.let(onHeard)
    }

    override fun onError(error: Int) = take(VoiceSearchEvent.Error(error))

    override fun onReadyForSpeech(params: Bundle?) = Unit

    override fun onBeginningOfSpeech() = Unit

    override fun onRmsChanged(rmsdB: Float) = Unit

    override fun onBufferReceived(buffer: ByteArray?) = Unit

    override fun onEndOfSpeech() = Unit

    override fun onPartialResults(partialResults: Bundle?) = Unit

    override fun onEvent(
        eventType: Int,
        params: Bundle?,
    ) = Unit

    private fun take(event: VoiceSearchEvent) {
        state = state.after(event)
    }

    private fun request(): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
}

/**
 * Voice input in the language of the app, or null where the device cannot recognize speech by
 * itself. It lets go of the recognizer when the caller leaves the screen.
 */
@Composable
internal fun rememberVoiceInput(onHeard: (String) -> Unit): VoiceInput? {
    val context = LocalContext.current.applicationContext
    val language =
        LocalResources.current.configuration.locales[0]
            .toLanguageTag()
    val heard by rememberUpdatedState(onHeard)
    val voice =
        remember(language) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
                VoiceInput({ SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }, language) { heard(it) }
            } else {
                null
            }
        } ?: return null
    DisposableEffect(voice) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) voice.checkLanguage(context)
        onDispose { voice.release() }
    }
    LifecycleResumeEffect(voice) { onPauseOrDispose { voice.stop() } }
    return voice.takeIf { it.hears }
}

/** The microphone in the search field. The permission is asked for on the first tap, never before. */
@Composable
internal fun MicButton(
    voice: VoiceInput,
    @StringRes label: Int = R.string.voice_search,
    onTap: () -> Unit = {},
) {
    val context = LocalContext.current
    val ask =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) voice.start() else voice.refused()
        }
    val listening = voice.state == VoiceSearchState.Listening
    IconButton(
        onClick = {
            onTap()
            when {
                listening -> voice.stop()
                context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> voice.start()
                else -> ask.launch(Manifest.permission.RECORD_AUDIO)
            }
        },
        modifier = Modifier.size(48.dp),
    ) {
        Icon(
            painterResource(if (listening) R.drawable.ic_remove else R.drawable.ic_mic),
            contentDescription = stringResource(if (listening) R.string.voice_search_stop else label),
        )
    }
}

/** Listening, or why nothing was heard, shown and said aloud. */
@Composable
internal fun VoiceSearchStatus(voice: VoiceInput) {
    val message =
        when (voice.state) {
            VoiceSearchState.Idle -> return
            VoiceSearchState.Listening -> R.string.voice_search_listening
            VoiceSearchState.Denied -> R.string.voice_record_refused
            VoiceSearchState.NoMatch -> R.string.voice_search_no_match
            VoiceSearchState.NoLanguage -> R.string.voice_search_no_language
            VoiceSearchState.Failed -> R.string.voice_search_failed
        }
    Text(
        stringResource(message),
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
    )
    if (voice.state == VoiceSearchState.Denied) {
        val context = LocalContext.current
        TextButton(
            onClick = {
                val page = Uri.fromParts("package", context.packageName, null)
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, page))
            },
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.voice_record_settings)) }
    }
}
