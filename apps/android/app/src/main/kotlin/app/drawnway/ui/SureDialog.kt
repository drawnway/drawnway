package app.drawnway.ui

import androidx.annotation.StringRes
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.drawnway.PlacePin
import app.drawnway.R
import app.drawnway.placeText

/** Asks before something that cannot be brought back goes. */
@Composable
internal fun SureDialog(
    @StringRes title: Int,
    @StringRes confirm: Int,
    text: String? = null,
    onSure: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = text?.let { { Text(it) } },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    onSure()
                },
            ) { Text(stringResource(confirm)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Asks before [place] leaves the saved ones. */
@Composable
internal fun RemovePlaceDialog(
    place: PlacePin,
    onForget: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val name = place.name ?: placeText(place.point)
    SureDialog(R.string.place_forget_title, R.string.place_forget_yes, name, onSure = { place.id?.let(onForget) }, onDismiss = onDismiss)
}
