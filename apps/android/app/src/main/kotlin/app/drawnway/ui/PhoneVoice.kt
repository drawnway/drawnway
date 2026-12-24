package app.drawnway.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.drawnway.R
import app.drawnway.heardText

/** Whether the driver let the voice service of the phone listen, and what to call when they do. */
internal data class PhoneVoiceChoice(
    val allowed: Boolean = false,
    val allow: () -> Unit = {},
)

internal val LocalPhoneVoice = compositionLocalOf { PhoneVoiceChoice() }

/** A field for the name of a street, typed or said. What is heard is looked for at once. */
@Composable
internal fun StreetField(
    text: String,
    onType: (String) -> Unit,
    onLook: () -> Unit,
) {
    val choice = LocalPhoneVoice.current
    val hear: (String) -> Unit = {
        onType(it)
        onLook()
    }
    val voice = rememberVoiceInput(hear)
    OutlinedTextField(
        value = text,
        onValueChange = {
            voice?.stop()
            onType(it)
        },
        label = { Text(stringResource(R.string.avoid_street_hint)) },
        singleLine = true,
        trailingIcon = { Mic(voice, choice.allowed, choice.allow, hear) },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onLook() }),
        modifier = Modifier.fillMaxWidth(),
    )
    voice?.let { VoiceSearchStatus(it) }
}

/** The microphone of the search: the phone by itself when it can, and its voice service when not. */
@Composable
internal fun Mic(
    voice: VoiceInput?,
    allowed: Boolean,
    onAllow: () -> Unit,
    onHeard: (String) -> Unit,
    @StringRes label: Int = R.string.voice_search,
    onTap: () -> Unit = {},
) {
    if (voice != null) MicButton(voice, label, onTap) else PhoneMic(allowed, onAllow, onHeard, label)
}

/** Asks for speech in the language of the app. */
@Composable
private fun rememberListenIntent(): Intent {
    val language =
        LocalResources.current.configuration.locales[0]
            .toLanguageTag()
    return remember(language) {
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
    }
}

/** Whether the phone can listen at all: by itself, or with its voice service. */
@Composable
internal fun canListen(): Boolean {
    val context = LocalContext.current
    val listen = rememberListenIntent()
    return remember(context, listen) {
        val alone = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        alone || listen.resolveActivity(context.packageManager) != null
    }
}

/**
 * The microphone of the search on a phone that cannot recognize speech by itself: its own voice
 * screen listens, and may send the audio to a server. So the driver is told, and asked once.
 * Nothing shows on a phone with no such screen.
 */
@Composable
private fun PhoneMic(
    allowed: Boolean,
    onAllow: () -> Unit,
    onHeard: (String) -> Unit,
    @StringRes label: Int,
) {
    val context = LocalContext.current
    val listen = rememberListenIntent()
    val here = remember(context) { listen.resolveActivity(context.packageManager) != null }
    if (!here) return
    val screen =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val heard = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            if (result.resultCode == Activity.RESULT_OK) heardText(heard)?.let(onHeard)
        }
    val start = {
        try {
            screen.launch(listen)
        } catch (_: ActivityNotFoundException) {
            // Taken off the phone since this screen opened. The keyboard is still there.
        }
    }
    var asking by rememberSaveable { mutableStateOf(false) }
    IconButton(onClick = { if (allowed) start() else asking = true }, modifier = Modifier.size(48.dp)) {
        Icon(painterResource(R.drawable.ic_mic), contentDescription = stringResource(label))
    }
    if (!asking) return
    AlertDialog(
        onDismissRequest = { asking = false },
        title = { Text(stringResource(label)) },
        text = { Text(stringResource(R.string.voice_search_phone)) },
        confirmButton = {
            TextButton(
                onClick = {
                    asking = false
                    onAllow()
                    start()
                },
            ) { Text(stringResource(R.string.voice_search_phone_yes)) }
        },
        dismissButton = { TextButton(onClick = { asking = false }) { Text(stringResource(R.string.cancel)) } },
    )
}
