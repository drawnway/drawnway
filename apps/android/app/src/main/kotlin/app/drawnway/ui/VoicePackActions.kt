package app.drawnway.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.drawnway.voice.VoicePack
import app.drawnway.voice.VoicePacks
import app.drawnway.voice.VoiceStudio

private const val ZIP = "application/zip"
private const val EXPORT_NAME = "drawnway-voice.zip"

/** What the menu can do with recorded voices. */
class VoicePackActions(
    val packs: VoicePacks,
    val studio: VoiceStudio,
    /** Asks for a pack to bring in. */
    val pick: () -> Unit,
    /** Asks where to write a pack, to share it. */
    val export: (VoicePack) -> Unit,
)

@Composable
internal fun rememberVoicePackActions(
    packs: VoicePacks,
    studio: VoiceStudio,
): VoicePackActions {
    val resolver = LocalContext.current.applicationContext.contentResolver
    // Kept across the activity being recreated while the file picker is open.
    var exporting by rememberSaveable { mutableStateOf<String?>(null) }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) packs.import { resolver.openInputStream(uri) }
        }
    val creator =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(ZIP)) { uri ->
            val pack =
                packs.state.value.packs
                    .firstOrNull { it.id == exporting }
            if (uri != null && pack != null) packs.export(pack) { resolver.openOutputStream(uri, "wt") }
        }
    return remember(packs, studio, picker, creator) {
        VoicePackActions(
            packs = packs,
            studio = studio,
            // Some file apps give a zip no type, so a plain file can be picked too.
            pick = { picker.launch(arrayOf(ZIP, "application/octet-stream")) },
            export = { pack ->
                exporting = pack.id
                creator.launch(EXPORT_NAME)
            },
        )
    }
}
