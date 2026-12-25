package app.drawnway.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.drawnway.BackupUnlock
import app.drawnway.R
import app.drawnway.UnlockAsk

private val TARGET = 48.dp

/** Asks for the recovery code of an encrypted backup being restored, or says it is damaged. */
@Composable
internal fun UnlockDialog(unlock: BackupUnlock) {
    val ask by unlock.ask.collectAsStateWithLifecycle()
    val asked = ask ?: return
    var code by rememberSaveable { mutableStateOf("") }
    val damaged = asked == UnlockAsk.Damaged
    val wrong =
        when (asked) {
            UnlockAsk.Code -> null
            UnlockAsk.Mistyped -> R.string.recovery_code_mistyped
            UnlockAsk.OtherCode -> R.string.recovery_code_other
            UnlockAsk.Damaged -> R.string.recovery_code_damaged
        }
    AlertDialog(
        onDismissRequest = unlock::dismiss,
        title = { Text(stringResource(R.string.recovery_code_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                if (!damaged) {
                    Text(stringResource(R.string.recovery_code_ask))
                    OutlinedTextField(
                        value = code,
                        onValueChange = { code = it },
                        keyboardOptions =
                            KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (wrong != null) {
                    Text(
                        stringResource(wrong),
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        },
        confirmButton = {
            if (!damaged) {
                TextButton(onClick = { unlock.answer(code) }, enabled = code.isNotBlank(), modifier = Modifier.heightIn(min = TARGET)) {
                    Text(stringResource(R.string.recovery_code_open))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = unlock::dismiss, modifier = Modifier.heightIn(min = TARGET)) { Text(stringResource(R.string.close)) }
        },
    )
}
